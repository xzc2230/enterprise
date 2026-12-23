package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.FileFolder;
import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.dto.FileView;
import com.ruoyi.aws.dto.FolderView;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.storage.S3ObjectGateway;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.S3Exception;

import static com.ruoyi.aws.domain.AwsValues.*;
import static com.ruoyi.aws.service.MetadataAccess.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class AwsFolderService {
    private final MetadataAccess db;

    private final RestoreReceipts receipts;

    private final FolderStoragePaths storagePaths;
    private final AwsStorageConfigMapper configs;
    private final S3ObjectGateway s3;
    private final ZipImportJournal zipImports;

    AwsFolderService(MetadataAccess db, RestoreReceipts receipts, FolderStoragePaths storagePaths,
                     AwsStorageConfigMapper configs, S3ObjectGateway s3, ZipImportJournal zipImports) {
        this.db = db;
        this.receipts = receipts;
        this.storagePaths = storagePaths;
        this.configs = configs;
        this.s3 = s3;
        this.zipImports = zipImports;
    }

    @Transactional(readOnly = true)
    public List<FileFolder> tree(long project, Long parent) {
        db.readable(project);
        if (parent != null) {
            FileFolder row = db.folders.selectById(id(parent));
            if (row == null || row.getProjectId() != project || row.getStatus() != FolderStatus.ACTIVE)
                throw StorageFailure.metadataMissing();
        }
        return db.folders.selectList(project,parent).stream().filter(f -> f.getStatus() == FolderStatus.ACTIVE).toList();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public String storagePath(long project, long folder) {
        var row = db.access.requireReadable(id(project),LoginUser.required());
        var current = db.folders.selectById(id(folder));
        String key = FolderStoragePaths.fullKey(row,storagePaths.prefix(project,current));
        var config = configs.selectById(row.getStorageConfigId());
        if (config==null) throw StorageFailure.missing();
        return config.getBucket()+"/"+key;
    }

    public long create(long project, Long parent, String name, String operator) {
        return createFolder(project,parent,name).getId();
    }

    public FileFolder createFolder(long project, Long parent, String name) {
        var writable = db.writable(id(project));
        var target = db.target(project,id(parent));
        var row = new FileFolder();
        row.setProjectId(project);
        row.setParentId(parent);
        row.setFolderName(name(name));
        requireUnreserved(project,target.getId(),row.getFolderName());
        row.setStatus(FolderStatus.ACTIVE);
        row.setCreatedBy(actor());
        repairAncestors(target,null);
        setPath(row,target);
        String prefix = storagePaths.prefix(project,target)+FolderStoragePaths.segment(row.getFolderName());
        String marker = FolderStoragePaths.fullKey(writable,prefix);
        var config = configs.selectByIdForUpdate(writable.getStorageConfigId());
        if (config == null || config.getStatus() != EnabledStatus.ENABLED) throw StorageFailure.conflict();
        row.setS3MarkerKey(marker);
        row.setS3MarkerConfigId(config.getId());
        try {
            changed(db.folders.insert(row));
        } catch (DuplicateKeyException duplicate) {
            throw StorageFailure.folderPathConflict();
        }
        try {
            s3.createFolderMarker(config,marker);
        } catch (S3ObjectGateway.NameExists occupied) {
            throw StorageFailure.folderPathConflict();
        } catch (S3Exception failure) {
            if (failure.statusCode() == 403) throw StorageFailure.folderStorageForbidden();
            throw StorageFailure.unavailable();
        } catch (SdkException failure) {
            throw StorageFailure.unavailable();
        }
        return row;
    }

    public FileFolder rename(long folder, String name) {
        FileFolder row = db.lockFolder(folder);
        activeNonRoot(row);
        String requested = name(name);
        if (!requested.equals(row.getFolderName())) requireUnreserved(row.getProjectId(),row.getParentId(),requested);
        row.setFolderName(requested);
        return relocate(row,db.target(row.getProjectId(),row.getParentId()));
    }

    public void move(long folder, long target, String operator) { moveFolder(folder,target); }

    public FileFolder moveFolder(long folder, long target) {
        FileFolder row = db.lockFolder(folder);
        activeNonRoot(row);
        if (target != row.getParentId()) requireUnreserved(row.getProjectId(),target,row.getFolderName());
        return relocate(row,db.target(row.getProjectId(),target));
    }

    private void requireUnreserved(long project, long parent, String name) {
        if (zipImports.reserved(project,parent,name,"")) throw StorageFailure.folderPathConflict();
    }

    private FileFolder relocate(FileFolder row, FileFolder target) {
        repairAncestors(target,row.getId());
        row.setParentId(target.getId());
        setPath(row,target);
        save(row);
        repairDescendants(row);
        return row;
    }

    private static void activeNonRoot(FileFolder row) {
        if (row.getParentId() == null || row.getStatus() != FolderStatus.ACTIVE) throw StorageFailure.metadataConflict();
    }

    private void save(FileFolder row) {
        row.setUpdatedBy(actor());
        changed(db.folders.update(row));
    }

    private void repairAncestors(FileFolder target, Long forbidden) {
        var chain = new ArrayDeque<FileFolder>();
        var seen = new HashSet<Long>();
        FileFolder cursor = target;
        while (cursor != null) {
            if (!seen.add(cursor.getId()) || cursor.getId().equals(forbidden)) throw StorageFailure.metadataConflict();
            chain.push(cursor);
            cursor = cursor.getParentId() == null ? null : db.target(target.getProjectId(),cursor.getParentId());
        }
        FileFolder parent = chain.pop();
        if (!"/".equals(parent.getPathCache()) || parent.getDepth() != 0) {
            changed(db.folders.repairRootCache(parent.getProjectId(),parent.getId(),actor()));
            parent.setPathCache("/");
            parent.setDepth(0);
        }
        while (!chain.isEmpty()) {
            FileFolder child = chain.pop();
            if (setPath(child,parent)) save(child);
            parent = child;
        }
    }

    private static boolean setPath(FileFolder row, FileFolder parent) {
        String prefix = parent.getParentId() == null ? "/" : parent.getPathCache() + "/";
        String path = prefix + row.getFolderName();
        if (path.getBytes(StandardCharsets.UTF_8).length > 65535) throw StorageFailure.metadataConflict();
        int depth = parent.getDepth() + 1;
        boolean differs = !Objects.equals(row.getDepth(),depth) || !path.equals(row.getPathCache());
        row.setDepth(depth);
        row.setPathCache(path);
        return differs;
    }

    private void repairDescendants(FileFolder root) {
        var queue = new ArrayDeque<FileFolder>();
        queue.add(root);
        while (!queue.isEmpty()) {
            FileFolder parent = queue.remove();
            for (FileFolder child : db.folders.selectList(root.getProjectId(),parent.getId())) {
                if (setPath(child,parent)) save(child);
                queue.add(child);
            }
        }
    }

    public void recycle(long folder,String key,boolean permanent) {
        var root = db.lockFolder(folder);
        if (root.getParentId() == null) throw StorageFailure.metadataConflict();
        var batch = db.batch(root.getProjectId(),folder,"FOLDER",key,permanent);
        if (batch.replay()) return;
        activeNonRoot(root);
        var queue = new ArrayDeque<FileFolder>();
        queue.add(root);
        while (!queue.isEmpty()) {
            FileFolder node = queue.remove();
            for (FileObject file : db.files.selectList(root.getProjectId(),node.getId())) {
                switch (file.getStatus()) {
                    case AVAILABLE -> db.recycle(file,batch);
                    case UPLOADING -> throw StorageFailure.metadataConflict();
                    case FAILED -> {
                        if (file.getFailureKind() == FailureKind.RECONCILIATION) throw StorageFailure.metadataConflict();
                        if (permanent) db.tasks.expediteFailedUploadCleanup(file.getProjectId(),file.getId());
                    }
                    default -> { }
                }
            }
            db.folders.selectList(root.getProjectId(),node.getId()).stream()
                    .filter(f -> f.getStatus() == FolderStatus.ACTIVE).forEach(queue::add);
            node.setStatus(FolderStatus.RECYCLED);
            node.setRecycledAt(batch.now());
            node.setPurgeAfter(batch.deadline());
            node.setRecycleBatchId(batch.id());
            save(node);
        }
        changed(db.queries.snapshotBatch(root.getProjectId(),batch.id()));
    }

    public FolderView restore(long folder, Long observed, Long targetId, String folderName) {
        long batch = id(observed);
        FileFolder root = db.lockFolder(folder);
        if (!Objects.equals(root.getRecycleBatchId(),batch) || root.getParentId() == null)
            throw StorageFailure.metadataConflict();
        var receipt = db.tasks.selectById(batch);
        if (receipt == null || !Objects.equals(receipt.getBusinessId(),folder)
                || !"RECYCLE_FOLDER".equals(receipt.getOperation())) throw StorageFailure.metadataConflict();
        if (root.getStatus() == FolderStatus.ACTIVE) {
            FolderView saved = receipts.folderResponse(receipt);
            if ((folderName != null && !saved.folderName().equals(name(folderName)))
                    || (targetId != null && !targetId.equals(saved.parentId()))) throw StorageFailure.metadataConflict();
            return saved;
        }
        String restoredName = folderName == null ? root.getFolderName() : name(folderName);
        long project = root.getProjectId();
        var target = db.target(project,targetId == null ? root.getParentId() : id(targetId));
        requireUnreserved(project,target.getId(),restoredName);
        repairAncestors(target,folder);
        var members = db.folders.selectRecycleBatch(project,batch);
        var byId = new HashMap<Long,FileFolder>();
        members.forEach(row -> byId.put(row.getId(),row));
        if (!byId.containsKey(folder)) throw StorageFailure.metadataConflict();
        Instant now = Instant.now();
        for (FileFolder member : members) {
            if (!member.getPurgeAfter().isAfter(now)) throw StorageFailure.metadataConflict();
            if (member.getId() != folder && !byId.containsKey(member.getParentId())) throw StorageFailure.metadataConflict();
        }
        for (FileFolder row : members) {
            if (row.getId() == folder) {
                row.setParentId(target.getId());
                row.setFolderName(restoredName);
            }
            row.setStatus(FolderStatus.ACTIVE);
            row.setRecycledAt(null);
            row.setPurgeAfter(null);
            save(row);
        }
        var restoredMembers = new LinkedHashMap<Long,FileView>();
        for (FileObject file : db.files.selectRecycleBatch(project,batch)) {
            if (!byId.containsKey(file.getFolderId())) throw StorageFailure.metadataConflict();
            changed(db.files.restoreFromBatch(project,file.getId(),batch,actor()));
            restoredMembers.put(file.getId(),FileView.of(db.files.selectByIdForUpdate(file.getId())));
        }
        FolderView restored = FolderView.of(relocate(byId.get(folder),target));
        receipts.recordFolder(batch,restored,restoredMembers);
        return restored;
    }
}
