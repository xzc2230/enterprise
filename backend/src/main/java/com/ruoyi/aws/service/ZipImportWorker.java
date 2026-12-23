package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.FileFolder;
import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.domain.StorageProject;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.mapper.ProjectManagementMapper;
import com.ruoyi.aws.storage.S3ObjectGateway;
import com.ruoyi.aws.storage.ZipImportObjects;
import jakarta.annotation.PreDestroy;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

import static com.ruoyi.aws.domain.AwsValues.FileOrigin.S3;
import static com.ruoyi.aws.domain.AwsValues.FileStatus.AVAILABLE;
import static com.ruoyi.aws.domain.AwsValues.FolderStatus.ACTIVE;
import static com.ruoyi.aws.service.ZipImportArchive.rejected;
import static com.ruoyi.aws.service.ZipImportJournal.Entry;
import static com.ruoyi.aws.service.ZipImportJournal.Job;

@Component
final class ZipImportWorker {
    private static final Logger LOG = LoggerFactory.getLogger(ZipImportWorker.class);
    private static final int CONCURRENT_OBJECTS = ZipImportObjects.CONCURRENT_REQUESTS;
    private static final int RECEIPT_BATCH_SIZE = 64;
    private static final int INSTALL_BATCH_SIZE = 128;
    private final ZipImportJournal journal;
    private final AwsZipImportService imports;
    private final MetadataAccess db;
    private final FolderStoragePaths paths;
    private final ProjectManagementMapper projects;
    private final AwsStorageConfigMapper configs;
    private final PublicationLocations locations;
    private final S3ObjectGateway gateway;
    private final ZipImportObjects objects;
    private final ObjectMapper json;
    private final AtomicBoolean busy = new AtomicBoolean();
    private final java.util.concurrent.ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("zip-import-worker").daemon().factory());
    private final java.util.concurrent.ExecutorService transfers = Executors.newFixedThreadPool(CONCURRENT_OBJECTS,
            Thread.ofPlatform().name("zip-import-object-", 0).daemon().factory());

    ZipImportWorker(ZipImportJournal journal, AwsZipImportService imports, MetadataAccess db, FolderStoragePaths paths,
                    ProjectManagementMapper projects, AwsStorageConfigMapper configs, PublicationLocations locations,
                    S3ObjectGateway gateway, ZipImportObjects objects, ObjectMapper json) {
        this.journal = journal;
        this.imports = imports;
        this.db = db;
        this.paths = paths;
        this.projects = projects;
        this.configs = configs;
        this.locations = locations;
        this.gateway = gateway;
        this.objects = objects;
        this.json = json;
    }

    @Scheduled(fixedDelayString = "${aws.zip-import.poll-ms:3000}", initialDelayString = "${aws.zip-import.poll-ms:3000}")
    void poll() {
        if (!busy.compareAndSet(false, true)) return;
        executor.execute(() -> {
            try {
                var job = journal.claim();
                if (job != null) process(job);
                cleanSource();
            } catch (RuntimeException e) {
                LOG.warn("ZIP import worker tick failed ({})", e.getClass().getSimpleName());
            } finally {
                busy.set(false);
            }
        });
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
        synchronized (transfers) {
            transfers.shutdown();
        }
    }

    void process(Job job) {
        long started = System.nanoTime();
        try {
            var project = journal.tx.execute(status -> target(job).project());
            var config = imports.configuration(job, project);
            var heartbeat = new Heartbeat(job);
            Path archive = Files.createTempFile("file-center-import-", ".zip");
            try (var s3 = objects.open(config)) {
                readSource(job, config, s3, archive, heartbeat);
                try (var zip = ZipImportArchive.open(archive)) {
                    var plan = ZipImportArchive.plan(zip);
                    validateKeys(project, job, plan);
                    String snapshotPrefix = project.getRootPrefix() + "/.file-center/published/zip-import/" + job.id() + "/";
                    objects.checkWritePolicy(s3, config, job.prefix(), snapshotPrefix);
                    checkPrefix(job, config, s3);
                    journal.fence(job, "file_count=?,directory_count=?", plan.files().size(), plan.directories().size());
                    logStage(job, "archive_ready", started);
                    long writing = System.nanoTime();
                    var resources = writeEntries(job, config, s3, zip, plan, snapshotPrefix, heartbeat);
                    logStage(job, "objects_written", writing);
                    long verifying = System.nanoTime();
                    verifyEntries(job, config, s3, resources, heartbeat);
                    logStage(job, "downloads_verified", verifying);
                    long installing = System.nanoTime();
                    install(job, plan, resources);
                    logStage(job, "available", installing);
                    logStage(job, "worker_total", started);
                } catch (java.util.zip.ZipException invalid) {
                    throw rejected("ZIP 格式错误或压缩数据已损坏");
                }
            } finally {
                deleteLocal(archive);
            }
        } catch (ZipImportJournal.LeaseLost ignored) {
            // The new claim resumes from persisted entries.
        } catch (ZipImportArchive.Rejected | S3ObjectGateway.NameExists | DuplicateKeyException invalid) {
            fail(job, invalid instanceof ZipImportArchive.Rejected ? invalid.getMessage() : "目标目录或 S3 对象已存在", false);
        } catch (StorageFailure invalid) {
            fail(job, "目标目录、项目权限或存储配置已变化，请检查导入目标", false);
        } catch (S3ObjectGateway.IntegrityFailure invalid) {
            fail(job, "S3 对象校验失败，导入目录仍未开放", true);
        } catch (RuntimeException | IOException failure) {
            LOG.warn("ZIP import {} paused ({})", job.id(), failure.getClass().getSimpleName());
            fail(job, "后台处理暂时失败，可重试并继续导入", true);
        }
    }

    private static void logStage(Job job, String stage, long started) {
        LOG.info("ZIP import {} claim={} stage={} elapsed_ms={}", job.id(), job.claim(), stage,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
    }

    private record Target(StorageProject project, FileFolder parent) {}

    private Target target(Job job) {
        var project = db.access.requireWritable(projects.scopedProject(job.project(), job.owner(), true));
        var parent = db.folders.selectByIdForUpdate(job.parent());
        if (parent == null || parent.getStatus() != ACTIVE || parent.getProjectId() != job.project())
            throw StorageFailure.metadataConflict();
        String prefix = FolderStoragePaths.fullKey(project, paths.prefix(job.project(), parent) + FolderStoragePaths.segment(job.version()));
        if (!job.prefix().equals(prefix)) throw StorageFailure.metadataConflict();
        imports.requireNewChild(job.project(), job.parent(), job.version(), job.id());
        return new Target(project, parent);
    }

    private void readSource(Job job, AwsStorageConfig config, S3Client s3, Path archive, Heartbeat heartbeat)
            throws IOException {
        try (var input = s3.getObject(r -> r.bucket(config.getBucket()).expectedBucketOwner(config.getVerifiedAccountId())
                .key(job.source()).ifMatch(job.sourceEtag()).versionId(job.sourceVersion()));
             var output = new FilterOutputStream(Files.newOutputStream(archive)) {
                 @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                     heartbeat.run();
                     out.write(bytes, offset, length);
                 }
             }) {
            if (!Objects.equals(input.response().versionId(), job.sourceVersion()) ||
                    !Objects.equals(input.response().eTag(), job.sourceEtag()) ||
                    !Objects.equals(input.response().contentLength(), job.size()) ||
                    !job.sha().equals(ZipImportArchive.copy(input, output, job.size(), null)))
                throw rejected("ZIP 上传完整性校验失败");
        }
    }

    private void checkPrefix(Job job, AwsStorageConfig config, S3Client s3) {
        if (Boolean.TRUE.equals(journal.sql.queryForObject("SELECT prefix_checked FROM tb_zip_import WHERE id=?",
                Boolean.class, job.id()))) return;
        var listing = s3.listObjectsV2(r -> r.bucket(config.getBucket()).expectedBucketOwner(config.getVerifiedAccountId())
                .prefix(job.prefix()).maxKeys(1));
        if (!listing.contents().isEmpty()) throw rejected("目标 S3 前缀已经有对象，请使用新的版本目录");
        journal.fence(job, "prefix_checked=TRUE");
    }

    private static void validateKeys(StorageProject project, Job job, ZipImportArchive.Plan plan) {
        var keys = new ArrayList<String>();
        plan.directories().forEach(path -> keys.add(job.prefix() + directoryKey(path)));
        plan.files().forEach(file -> keys.add(job.prefix() + fileKey(file.getName())));
        keys.add(job.prefix() + plan.manifestName());
        String start = project.getRootPrefix() + "/objects/by-folder/";
        for (String key : keys) FolderStoragePaths.fullKey(project, key.substring(start.length()));
    }

    private List<Entry> writeEntries(Job job, AwsStorageConfig config, S3Client s3, ZipFile zip,
                                     ZipImportArchive.Plan plan, String snapshots, Heartbeat heartbeat) throws IOException {
        var saved = new HashMap<String, Entry>();
        for (var entry : journal.entries(job)) saved.put(entry.path(), entry);
        var receipts = new ReceiptBatch(job);
        ArrayList<Entry> resources;
        try {
            resources = parallel(plan.files(), file -> {
                heartbeat.run();
                String path = file.getName();
                Entry existing = saved.get(path);
                if (existing != null) {
                    if (existing.size() != file.getSize()) throw rejected("ZIP 与已记录的导入进度不一致");
                    return existing;
                }
                Path entryFile = Files.createTempFile("file-center-entry-", ".tmp");
                try {
                    String sha = ZipImportArchive.extract(zip, file, entryFile);
                    var entry = write(job, config, s3, snapshots, path, file.getSize(), sha, contentType(path), entryFile);
                    receipts.add(entry);
                    return entry;
                } finally {
                    deleteLocal(entryFile);
                }
            });
        } catch (IOException | RuntimeException failure) {
            try { receipts.flush(); }
            catch (RuntimeException flushFailure) {
                if (flushFailure != failure) failure.addSuppressed(flushFailure);
            }
            throw failure;
        }
        receipts.flush();
        var nonempty = new HashSet<String>();
        for (var directory : plan.directories()) nonempty.add(parentPath(directory));
        for (var resource : resources) nonempty.add(parentPath(resource.path()));
        // Nonempty folders are implicit S3 prefixes. Empty leaves need an actual marker.
        var emptyDirectories = plan.directories().stream().filter(path -> !nonempty.contains(path)).toList();
        parallel(emptyDirectories, directory -> {
            heartbeat.run();
            gateway.createFolderMarker(s3, config, job.prefix() + directoryKey(directory));
            return directory;
        });
        heartbeat.run();
        var manifest = saved.get(plan.manifestName());
        if (manifest == null) {
            manifest = writeManifest(job, config, s3, snapshots, plan.manifestName(), resources);
            journal.record(job, List.of(manifest), false);
        }
        resources.add(manifest);
        return resources;
    }

    private void verifyEntries(Job job, AwsStorageConfig config, S3Client s3, List<Entry> resources,
                               Heartbeat heartbeat) throws IOException {
        parallel(resources, entry -> {
            heartbeat.run();
            objects.verify(s3, config, entry.key(), entry.version(), entry.etag(), entry.size(), entry.type(), entry.sha(), job.id());
            if (!entry.key().equals(entry.readKey()))
                objects.verify(s3, config, entry.readKey(), entry.readVersion(), entry.readEtag(), entry.size(), entry.type(), entry.sha(), job.id());
            return entry;
        });
    }

    private Entry writeManifest(Job job, AwsStorageConfig config, S3Client s3, String snapshots,
                                String name, List<Entry> resources) throws IOException {
        Path content = Files.createTempFile("file-center-entry-", ".tmp");
        try {
            try (var output = Files.newOutputStream(content)) {
                json.writeValue(output, manifest(job, config, resources));
            }
            long size = Files.size(content);
            String sha;
            try (var input = Files.newInputStream(content)) {
                sha = ZipImportArchive.copy(input, java.io.OutputStream.nullOutputStream(), size, null);
            }
            return write(job, config, s3, snapshots, name, size, sha, "application/json", content);
        } finally {
            deleteLocal(content);
        }
    }

    private interface ObjectWork<T, R> { R run(T item) throws IOException; }

    private <T, R> ArrayList<R> parallel(List<T> items, ObjectWork<T, R> operation) throws IOException {
        var results = new ArrayList<R>(Collections.nCopies(items.size(), null));
        var next = new AtomicInteger();
        var failure = new AtomicReference<Exception>();
        var lanes = new CompletableFuture<?>[Math.min(CONCURRENT_OBJECTS, items.size())];
        synchronized (transfers) {
            for (int lane = 0; lane < lanes.length; lane++) {
                lanes[lane] = CompletableFuture.runAsync(() -> {
                    while (failure.get() == null) {
                        int index = next.getAndIncrement();
                        if (index >= items.size()) return;
                        try { results.set(index, operation.run(items.get(index))); }
                        catch (IOException | RuntimeException failed) { failure.compareAndSet(null, failed); }
                    }
                }, transfers);
            }
        }
        // Drain active operations before closing their ZIP and S3 client.
        CompletableFuture.allOf(lanes).join();
        if (failure.get() instanceof IOException io) throw io;
        if (failure.get() instanceof RuntimeException runtime) throw runtime;
        return results;
    }

    private final class ReceiptBatch {
        private final Job job;
        private final List<Entry> pending = new ArrayList<>(RECEIPT_BATCH_SIZE);
        private long started;
        private RuntimeException writeFailure;

        ReceiptBatch(Job job) { this.job = job; }

        synchronized void add(Entry entry) {
            if (writeFailure != null) throw writeFailure;
            long now = System.nanoTime();
            if (pending.isEmpty()) started = now;
            pending.add(entry);
            if (pending.size() >= RECEIPT_BATCH_SIZE || now - started >= TimeUnit.MILLISECONDS.toNanos(500)) flush();
        }

        synchronized void flush() {
            if (writeFailure != null) throw writeFailure;
            if (pending.isEmpty()) return;
            try {
                journal.record(job, pending, true);
            } catch (RuntimeException failed) {
                // Let the next claim reconcile conditional S3 writes if the receipt transaction failed.
                writeFailure = failed;
                throw failed;
            }
            pending.clear();
        }
    }

    private Entry write(Job job, AwsStorageConfig config, S3Client s3, String snapshots,
                        String path, long length, String sha, String type, Path content) {
        String key = job.prefix() + fileKey(path);
        var physical = objects.put(s3, config, key, type, length, sha, job.id(), content);
        String readKey = key;
        var read = physical;
        if (!S3ObjectGateway.immutableVersion(physical.version())) {
            readKey = snapshots + MetadataAccess.hash(path);
            read = objects.put(s3, config, readKey, type, length, sha, job.id(), content);
        }
        return new Entry(path, key, readKey, sha, length, type, physical.version(), physical.etag(), physical.writtenAt(),
                read.version(), read.etag(), read.writtenAt());
    }

    private static Map<String, Object> manifest(Job job, AwsStorageConfig config, List<Entry> resources) {
        var files = resources.stream().map(entry -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("path", entry.path());
            item.put("size", entry.size());
            item.put("sha256", entry.sha());
            item.put("s3Key", entry.readKey());
            if (S3ObjectGateway.immutableVersion(entry.readVersion())) item.put("versionId", entry.readVersion());
            return item;
        }).toList();
        // A lost write response must regenerate the same bytes, including field order across JVMs.
        Map<String, Object> storage = new LinkedHashMap<>();
        storage.put("bucket", config.getBucket());
        storage.put("region", config.getRegion());
        storage.put("prefix", job.prefix());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", 1);
        result.put("version", job.version());
        result.put("storage", storage);
        result.put("files", files);
        return result;
    }

    private void install(Job job, ZipImportArchive.Plan plan, List<Entry> entries) {
        journal.tx.executeWithoutResult(status -> {
            var target = target(job);
            imports.configuration(job, target.project());
            var currentConfig = configs.selectByIdForUpdate(job.config());
            if (currentConfig == null || currentConfig.getConfigVersion() != job.configVersion())
                throw StorageFailure.projectConflict();
            journal.fence(job, "lease_until=CURRENT_TIMESTAMP(6)+INTERVAL 5 MINUTE");
            var heartbeat = new Heartbeat(job);
            var directories = new HashMap<String, FileFolder>();
            var root = folder(job, target.parent(), job.version());
            MetadataAccess.changed(db.folders.insert(root));
            directories.put("", root);
            installDirectories(job, plan.directories(), directories, heartbeat);
            var cleanupRoute = locations.captureImportCleanupRoute(job.config());
            Long manifest = null;
            for (int offset = 0; offset < entries.size(); offset += INSTALL_BATCH_SIZE) {
                heartbeat.run();
                var batch = entries.subList(offset, Math.min(offset + INSTALL_BATCH_SIZE, entries.size()));
                var files = batch.stream().map(entry -> file(job, directories.get(parentPath(entry.path())), entry)).toList();
                if (db.files.insertAvailableBatch(files) != files.size()) throw StorageFailure.metadataConflict();
                locations.rememberImported(cleanupRoute, files);
                journal.attachFiles(job, batch, files);
                for (int i = 0; i < batch.size(); i++) {
                    if (batch.get(i).path().equals(plan.manifestName())) manifest = files.get(i).getId();
                }
            }
            if (manifest == null) throw StorageFailure.metadataConflict();
            journal.fence(job, """
                    status='SUCCEEDED',retryable=FALSE,error_message=NULL,lease_until=NULL,
                    folder_id=?,manifest_file_id=?,cleanup_at=CURRENT_TIMESTAMP(6)
                    """, root.getId(), manifest);
        });
    }

    private void installDirectories(Job job, List<String> paths, Map<String, FileFolder> directories,
                                    Heartbeat heartbeat) {
        var levels = new TreeMap<Long, List<String>>();
        for (String path : paths) {
            long depth = path.chars().filter(character -> character == '/').count();
            levels.computeIfAbsent(depth, unused -> new ArrayList<>()).add(path);
        }
        for (var level : levels.values()) {
            for (int offset = 0; offset < level.size(); offset += INSTALL_BATCH_SIZE) {
                heartbeat.run();
                var batch = level.subList(offset, Math.min(offset + INSTALL_BATCH_SIZE, level.size()));
                var folders = batch.stream().map(path -> folder(job, directories.get(parentPath(path)), baseName(path))).toList();
                for (int i=0;i<batch.size();i++) {
                    folders.get(i).setS3MarkerKey(job.prefix()+directoryKey(batch.get(i)));
                    folders.get(i).setS3MarkerConfigId(job.config());
                }
                if (db.folders.insertActiveBatch(folders) != folders.size()) throw StorageFailure.metadataConflict();
                for (int i = 0; i < batch.size(); i++) {
                    var folder = folders.get(i);
                    if (folder.getId() == null) throw StorageFailure.metadataConflict();
                    directories.put(batch.get(i), folder);
                }
            }
        }
    }

    private static FileFolder folder(Job job, FileFolder parent, String name) {
        var folder = new FileFolder();
        folder.setProjectId(job.project());
        folder.setParentId(parent.getId());
        folder.setFolderName(name);
        folder.setDepth(parent.getDepth() + 1);
        folder.setPathCache((parent.getParentId() == null ? "" : parent.getPathCache()) + "/" + name);
        folder.setStatus(ACTIVE);
        folder.setCreatedBy("user:" + job.owner());
        return folder;
    }

    private static FileObject file(Job job, FileFolder folder, Entry entry) {
        var file = new FileObject();
        file.setProjectId(job.project());
        file.setFolderId(folder.getId());
        file.setStorageConfigId(job.config());
        file.setCreatedBy("user:" + job.owner());
        file.setDisplayName(baseName(entry.path()));
        int dot = file.getDisplayName().lastIndexOf('.');
        if (dot > 0 && dot + 1 < file.getDisplayName().length()) {
            String extension = file.getDisplayName().substring(dot + 1).toLowerCase(Locale.ROOT);
            if (extension.codePointCount(0, extension.length()) <= 64) file.setExtension(extension);
        }
        file.setOrigin(S3);
        file.setStatus(AVAILABLE);
        file.setContentType(entry.type());
        file.setSizeBytes(entry.size());
        file.setSha256(entry.sha());
        file.setObjectKey(entry.key());
        file.setEtag(entry.readEtag());
        file.setObjectVersionId(entry.readVersion());
        if (!entry.readKey().equals(entry.key())) {
            file.setPublishedObjectKey(entry.readKey());
            file.setPhysicalObjectKey(entry.key());
            file.setPhysicalEtag(entry.etag());
            file.setPhysicalVersion(entry.version());
        }
        return file;
    }

    private void fail(Job job, String message, boolean retryable) {
        boolean automatic = retryable && job.attempts() < 3;
        try {
            journal.fence(job, """
                    status=?,retryable=?,error_message=?,lease_until=NULL,due_at=CURRENT_TIMESTAMP(6)+INTERVAL 15 SECOND,
                    cleanup_at=IF(?,NULL,CURRENT_TIMESTAMP(6)+INTERVAL 7 DAY)
                    """, automatic ? "RETRY" : "FAILED", retryable, abbreviate(message), automatic);
        } catch (ZipImportJournal.LeaseLost ignored) {
            // The new claim owns the state.
        }
    }

    private void cleanSource() {
        journal.tx.executeWithoutResult(status -> {
            var ids = journal.sql.queryForList("""
                    SELECT id FROM tb_zip_import WHERE cleaned=FALSE AND cleanup_at<=CURRENT_TIMESTAMP(6)
                        AND status IN ('UPLOADING','FAILED','SUCCEEDED','EXPIRED')
                    ORDER BY cleanup_at LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, String.class);
            if (ids.isEmpty()) return;
            var job = journal.get(ids.getFirst(), false);
            try {
                var config = configs.selectById(job.config());
                if (config == null || config.getConfigVersion() != job.configVersion()) throw StorageFailure.projectConflict();
                gateway.abort(config, AwsZipImportService.source(job), job.remote());
                objects.removeSource(config, job.source(), job.sourceVersion(), job.sourceEtag(), job.id());
                journal.sql.update("""
                        UPDATE tb_zip_import SET cleaned=TRUE, retryable=FALSE,
                            status=IF(status='UPLOADING','EXPIRED',status) WHERE id=?
                        """, job.id());
            } catch (RuntimeException failure) {
                LOG.warn("ZIP import {} source cleanup deferred ({})", job.id(), failure.getClass().getSimpleName());
                journal.sql.update("""
                        UPDATE tb_zip_import SET cleanup_at=CURRENT_TIMESTAMP(6)+INTERVAL 1 HOUR,
                            retryable=FALSE,status=IF(status='UPLOADING','EXPIRED',status) WHERE id=?
                        """, job.id());
            }
        });
    }

    private final class Heartbeat {
        private final Job job;
        private long last = System.nanoTime();
        Heartbeat(Job job) { this.job = job; }
        synchronized void run() {
            long now = System.nanoTime();
            if (now - last < TimeUnit.SECONDS.toNanos(15)) return;
            journal.renew(job);
            last = now;
        }
    }

    private static String contentType(String path) {
        return MediaTypeFactory.getMediaType(path).orElse(MediaType.APPLICATION_OCTET_STREAM).toString();
    }

    private static String baseName(String path) { return path.substring(path.lastIndexOf('/') + 1); }
    private static String parentPath(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private static String directoryKey(String path) {
        var key = new StringBuilder();
        for (String segment : path.split("/")) key.append(FolderStoragePaths.segment(segment));
        return key.toString();
    }

    private static String fileKey(String path) {
        String parent = parentPath(path);
        return (parent.isEmpty() ? "" : directoryKey(parent)) + baseName(path);
    }

    private static void deleteLocal(Path path) {
        try { Files.deleteIfExists(path); }
        catch (IOException failure) { LOG.warn("Could not remove ZIP import scratch file ({})", failure.getClass().getSimpleName()); }
    }

    private static String abbreviate(String message) {
        int count = message.codePointCount(0, message.length());
        return count > 512 ? message.substring(0, message.offsetByCodePoints(0, 512)) : message;
    }
}
