package com.ruoyi.aws.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.domain.StorageProject;
import com.ruoyi.aws.dto.UploadCompleteRequest;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.storage.S3ObjectGateway;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import software.amazon.awssdk.core.exception.SdkException;

import static com.ruoyi.aws.domain.AwsValues.EnabledStatus.ENABLED;
import static com.ruoyi.aws.service.ZipImportJournal.Job;

@Service
public class AwsZipImportService {
    private static final Logger LOG = LoggerFactory.getLogger(AwsZipImportService.class);
    public record Start(String id, Long projectId, Long parentId, String version, Long sizeBytes, String sha256) {}
    public record View(String id, long parentId, String version, String status, int fileCount, int directoryCount,
                       int completedCount, String error, boolean retryable, boolean canUpload,
                       Long folderId, Long manifestFileId, long partSizeBytes,
                       @JsonInclude(JsonInclude.Include.NON_NULL) List<S3ObjectGateway.SignedPart> uploadParts,
                       @JsonInclude(JsonInclude.Include.NON_NULL) List<UploadCompleteRequest.Part> uploadedParts) {}

    private final ZipImportJournal journal;
    private final MetadataAccess db;
    private final FolderStoragePaths paths;
    private final AwsStorageConfigMapper configs;
    private final S3ObjectGateway s3;

    AwsZipImportService(ZipImportJournal journal, MetadataAccess db, FolderStoragePaths paths,
                       AwsStorageConfigMapper configs, S3ObjectGateway s3) {
        this.journal = journal;
        this.db = db;
        this.paths = paths;
        this.configs = configs;
        this.s3 = s3;
    }

    public List<View> list(long project, long parent) {
        db.readable(project);
        long user = LoginUser.required().userId();
        return journal.list(project, parent).stream().map(j -> view(j, user)).toList();
    }

    public View get(String id) {
        var job = require(id, false);
        db.readable(job.project());
        return view(job, LoginUser.required().userId());
    }

    public View start(Start input) {
        String id = identifier(input.id());
        long projectId = MetadataAccess.id(input.projectId()), parentId = MetadataAccess.id(input.parentId());
        String version = MetadataAccess.name(input.version());
        if (!version.matches("[0-9A-Za-z][0-9A-Za-z._+-]{0,31}") || version.endsWith(".") ||
                input.sizeBytes() == null || input.sizeBytes() < 1 || input.sizeBytes() > ZipImportArchive.MAX_ARCHIVE ||
                input.sha256() == null || !input.sha256().matches("[0-9a-f]{64}"))
            throw StorageFailure.invalidUpload("ZIP_IMPORT_INPUT", "请输入有效的版本目录名，并选择不超过 256 MiB 的 ZIP");
        long user = LoginUser.required().userId();
        journal.tx.executeWithoutResult(status -> {
            var project = db.writable(projectId);
            var existing = journal.get(id, true);
            if (existing != null) {
                if (existing.project() != projectId || existing.parent() != parentId || existing.owner() != user ||
                        !existing.version().equals(version) || existing.size() != input.sizeBytes() ||
                        !existing.sha().equals(input.sha256())) throw StorageFailure.metadataConflict();
                return;
            }
            var parent = db.target(projectId, parentId);
            requireNewChild(projectId, parent.getId(), version, id);
            var config = configs.selectByIdForUpdate(project.getStorageConfigId());
            if (config == null || config.getStatus() != ENABLED) throw StorageFailure.conflict();
            String prefix = FolderStoragePaths.fullKey(project, paths.prefix(projectId, parent) + FolderStoragePaths.segment(version));
            String source = project.getRootPrefix() + "/objects/.zip-imports/" + id + ".zip";
            MetadataAccess.changed(journal.sql.update("""
                    INSERT INTO tb_zip_import (id,project_id,parent_id,version_name,storage_config_id,binding_version,
                        config_version,owner_id,target_prefix,source_key,archive_size,archive_sha,status,cleanup_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,'UPLOADING',CURRENT_TIMESTAMP(6)+INTERVAL 1 DAY)
                    """, id, projectId, parentId, version, config.getId(), project.getBindingVersion(),
                    config.getConfigVersion(), user, prefix, source, input.sizeBytes(), input.sha256()));
        });
        return journal.tx.execute(status -> {
            var project = db.writable(projectId);
            var job = require(id, true);
            if (!job.state().equals("UPLOADING")) return view(job, user);
            var config = configuration(job, project);
            try {
                var file = source(job);
                var lengths = IntStream.rangeClosed(1, UploadPolicy.count(job.size()))
                        .mapToObj(part -> UploadPolicy.size(job.size(), part)).toList();
                String remote = job.remote();
                List<UploadCompleteRequest.Part> uploaded = List.of();
                if (remote == null) {
                    remote = s3.open(config, file, id);
                    MetadataAccess.changed(journal.sql.update("UPDATE tb_zip_import SET remote_id=? WHERE id=?", remote, id));
                } else {
                    var stored = s3.head(config, file, null);
                    if (stored != null) {
                        queue(job, stored);
                        return view(require(id, false), user);
                    }
                    uploaded = s3.uploadedParts(config, file, remote, lengths);
                }
                return view(job, user, s3.signParts(config, file, remote, lengths), uploaded);
            } catch (SdkException | S3ObjectGateway.UnprovenVersion failure) {
                throw StorageFailure.unavailable();
            }
        });
    }

    public S3ObjectGateway.Signed sign(String id, int part) {
        return journal.tx.execute(status -> {
            var hint = require(id, false);
            var project = db.writable(hint.project());
            var job = require(id, true);
            requireUpload(job);
            try {
                return s3.sign(configuration(job, project), source(job), job.remote(), part, UploadPolicy.size(job.size(), part));
            } catch (SdkException failure) {
                throw StorageFailure.unavailable();
            }
        });
    }

    public View complete(String id, UploadCompleteRequest request) {
        return journal.tx.execute(status -> {
            var hint = require(id, false);
            var project = db.writable(hint.project());
            var job = require(id, true);
            long user = requireOwner(job);
            if (!job.state().equals("UPLOADING")) return view(job, user);
            requireUpload(job);
            int count = UploadPolicy.count(job.size());
            var parts = new HashSet<Integer>();
            if (!job.sha().equals(request.sha256()) || request.parts().size() != count)
                throw StorageFailure.invalidMetadata();
            for (var part : request.parts()) {
                if (part.partNumber() < 1 || part.partNumber() > count || !parts.add(part.partNumber()))
                    throw StorageFailure.invalidMetadata();
            }
            var config = configuration(job, project);
            var file = source(job);
            try {
                var stored = s3.head(config, file, null);
                if (stored == null) {
                    var sorted = request.parts().stream().sorted(java.util.Comparator.comparingInt(UploadCompleteRequest.Part::partNumber)).toList();
                    stored = s3.complete(config, file, job.remote(), sorted, UploadPolicy.PART_SIZE);
                }
                queue(job, stored);
            } catch (S3ObjectGateway.IntegrityFailure invalid) {
                throw StorageFailure.uploadFailed();
            } catch (SdkException | S3ObjectGateway.UnprovenVersion failure) {
                throw StorageFailure.unavailable();
            }
            return view(require(id, false), user);
        });
    }

    private void queue(Job job, S3ObjectGateway.Identity stored) {
        if (stored == null || stored.length() != job.size() || stored.etag() == null ||
                !job.id().equals(stored.metadata().get("upload-session")) ||
                !job.sha().equals(stored.metadata().get("sha256"))) throw StorageFailure.uploadFailed();
        MetadataAccess.changed(journal.sql.update("""
                UPDATE tb_zip_import SET status='QUEUED',source_version=?,source_etag=?,
                    due_at=CURRENT_TIMESTAMP(6),cleanup_at=NULL WHERE id=?
                """, stored.version(), stored.etag(), job.id()));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                LOG.info("ZIP import {} stage=upload_confirmed archive_bytes={}", job.id(), job.size());
            }
        });
    }

    public View retry(String id) {
        return journal.tx.execute(status -> {
            var hint = require(id, false);
            var project = db.writable(hint.project());
            var job = require(id, true);
            long user = requireOwner(job);
            configuration(job, project);
            if (!job.retryable() || !List.of("FAILED", "RETRY").contains(job.state()))
                throw StorageFailure.metadataConflict();
            MetadataAccess.changed(journal.sql.update("""
                    UPDATE tb_zip_import SET status='QUEUED',attempts=0,retryable=FALSE,error_message=NULL,
                        due_at=CURRENT_TIMESTAMP(6),cleanup_at=NULL
                    WHERE id=? AND cleaned=FALSE AND (cleanup_at IS NULL OR cleanup_at>CURRENT_TIMESTAMP(6))
                    """, id));
            return view(require(id, false), user);
        });
    }

    void requireNewChild(long project, long parent, String name, String except) {
        if (Boolean.TRUE.equals(journal.sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_file_folder
                    WHERE project_id=? AND parent_id=? AND folder_name=? AND status='ACTIVE')
                """, Boolean.class, project, parent, name)) || journal.reserved(project, parent, name, except))
            throw StorageFailure.folderPathConflict();
    }

    AwsStorageConfig configuration(Job job, StorageProject project) {
        var config = configs.selectById(job.config());
        if (config == null || config.getStatus() != ENABLED || config.getConfigVersion() != job.configVersion() ||
                project == null || project.getStatus() != ENABLED || project.getStorageConfigId() != job.config() ||
                project.getBindingVersion() != job.binding()) throw StorageFailure.projectConflict();
        return config;
    }

    static FileObject source(Job job) {
        var file = new FileObject();
        file.setObjectKey(job.source());
        file.setContentType("application/zip");
        file.setSha256(job.sha());
        file.setSizeBytes(job.size());
        return file;
    }

    private static void requireUpload(Job job) {
        requireOwner(job);
        if (!job.state().equals("UPLOADING") || job.remote() == null) throw StorageFailure.metadataConflict();
    }

    private static long requireOwner(Job job) {
        long user = LoginUser.required().userId();
        if (job.owner() != user) throw StorageFailure.metadataMissing();
        return user;
    }

    private Job require(String id, boolean lock) {
        var job = journal.get(identifier(id), lock);
        if (job == null) throw StorageFailure.metadataMissing();
        return job;
    }

    private static String identifier(String id) {
        if (id == null || !id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
            throw StorageFailure.invalidMetadata();
        return UUID.fromString(id).toString();
    }

    private static View view(Job job, long user) {
        return view(job, user, null, null);
    }

    private static View view(Job job, long user, List<S3ObjectGateway.SignedPart> parts,
                             List<UploadCompleteRequest.Part> uploaded) {
        return new View(job.id(), job.parent(), job.version(), job.state(), job.files(), job.directories(), job.completed(),
                job.error(), job.owner() == user && job.retryable(), job.owner() == user && job.state().equals("UPLOADING"),
                job.folder(), job.manifest(), UploadPolicy.PART_SIZE, parts, uploaded);
    }
}
