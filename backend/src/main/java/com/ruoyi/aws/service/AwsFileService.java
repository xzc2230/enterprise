package com.ruoyi.aws.service;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import com.ruoyi.aws.dto.FileView;
import com.ruoyi.aws.mapper.MetadataQueryMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import static com.ruoyi.aws.service.MetadataAccess.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class AwsFileService {
    private final MetadataAccess db;
    private final MetadataQueryMapper queries;
    private final UploadProgressReader uploadProgress;

    private final RestoreReceipts receipts;
    private final AwsDownloadTokenService tokens;
    private final com.ruoyi.framework.security.PermissionService permissions;

    AwsFileService(MetadataAccess db, MetadataQueryMapper queries, RestoreReceipts receipts,AwsDownloadTokenService tokens,
                   com.ruoyi.framework.security.PermissionService permissions, UploadProgressReader uploadProgress) {
        this.uploadProgress=uploadProgress;
        this.tokens=tokens;
        this.permissions=permissions;
        this.receipts = receipts;
        this.db = db;
        this.queries = queries;
    }

    public record Page<T>(List<T> items, long total) {}
    public record Reference(long releaseId, String releaseNo, String status, String fileRole) {}
    public record Location(long storageConfigId, String region, String bucket) {}
    public record Detail(@JsonUnwrapped FileView file, @JsonUnwrapped Location location, List<Reference> references,
                         @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                         String downloadUrl) {}
    public record RecycleEntry(String kind, long id, long projectId, String name, Instant recycledAt,
                               Instant purgeAfter, long recycleBatchId) {}

    private static MetadataQueryMapper.Filter filter(long project, Long folder, String search, FileStatus status,
                                                    int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 200) throw StorageFailure.invalidMetadata();
        return new MetadataQueryMapper.Filter(project,folder,search,status == null ? null : status.name(),
                (long)(page - 1) * pageSize,pageSize);
    }

    @Transactional(readOnly = true)
    public Page<FileView> list(long project, Long folder, String search, FileStatus status, int page, int pageSize) {
        db.readable(project);
        if (folder != null) {
            var container = db.folders.selectById(id(folder));
            if (container == null || container.getProjectId() != project) throw StorageFailure.metadataMissing();
        }
        var filter = filter(project,folder,search,status,page,pageSize);
        var files = queries.list(filter);
        var progress = uploadProgress.read(project, files);
        return new Page<>(files.stream().map(file -> FileView.of(file, progress.get(file.getId()))).toList(),queries.count(filter));
    }

    @Transactional(readOnly = true)
    public Page<RecycleEntry> recycleBin(long project, int page, int pageSize) {
        db.readable(project);
        var filter = filter(project,null,null,null,page,pageSize);
        return new Page<>(queries.bin(filter),queries.binCount(filter));
    }

    @Transactional(readOnly = true)
    public Detail get(long id) {
        var row = db.files.selectById(id(id));
        if (row == null) throw StorageFailure.metadataMissing();
        db.readable(row.getProjectId());
        String link=permissions.hasPermi("aws:file:download")?tokens.link(row.getProjectId(),id,null):null;
        var progress = uploadProgress.read(row.getProjectId(), List.of(row));
        return new Detail(FileView.of(row, progress.get(row.getId())),queries.location(row.getProjectId(),id),queries.references(row.getProjectId(),id),link);
    }

    // The authenticated immutable user ID supplies audit identity for these service entry points.
    public void rename(long file, String displayName, String operator) { rename(file,displayName); }

    public FileView rename(long file, String displayName) {
        var row = db.lockFile(file);
        row.setDisplayName(name(displayName));
        if (row.getStatus()==FileStatus.FAILED && row.getFailureKind()==com.ruoyi.aws.domain.AwsValues.FailureKind.UPLOAD) {
            changed(db.files.renameFailed(row.getProjectId(),row.getId(),row.getDisplayName(),actor()));
            return FileView.of(row);
        }
        return update(row);
    }

    public void dismissFailed(long file) {
        var row=db.lockFile(file);
        changed(db.files.dismissFailed(row.getProjectId(),row.getId(),actor()));
        db.tasks.expediteFailedUploadCleanup(row.getProjectId(),row.getId());
    }

    public FileView move(long file, long folder) {
        var row = db.lockFile(file);
        row.setFolderId(db.target(row.getProjectId(),folder).getId());
        return update(row);
    }

    private FileView update(FileObject row) {
        row.setUpdatedBy(actor());
        changed(db.files.update(row));
        return FileView.of(row);
    }

    public void recycleWithKey(long file,String key,boolean permanent) {
        var row = db.lockFile(file);
        var batch = db.batch(row.getProjectId(),file,"FILE",key,permanent);
        if (!batch.replay()) {
            db.recycle(row,batch);
            changed(queries.snapshotBatch(row.getProjectId(),batch.id()));
        }
    }

    public FileView restore(long file, Long batch, Long targetFolder, String displayName) {
        long observed = id(batch);
        FileObject row = db.lockFile(file);
        if (!Objects.equals(row.getRecycleBatchId(),observed)) throw StorageFailure.metadataConflict();
        var receipt = db.tasks.selectById(observed);
        if (row.getStatus() != FileStatus.RECYCLED) {
            FileView saved = receipts.fileResponse(receipt,file);
            if ((targetFolder != null && saved.folderId() != id(targetFolder))
                    || (displayName != null && !saved.displayName().equals(name(displayName)))) throw StorageFailure.metadataConflict();
            return saved;
        }
        long target = targetFolder == null ? row.getFolderId() : id(targetFolder);
        String requestedName = displayName == null ? row.getDisplayName() : name(displayName);
        db.target(row.getProjectId(),target);
        changed(queries.restore(row.getProjectId(),row.getId(),observed,target,requestedName,actor()));
        FileView restored = FileView.of(db.files.selectByIdForUpdate(row.getId()));
        receipts.recordFile(receipt,restored);
        return restored;
    }
}
