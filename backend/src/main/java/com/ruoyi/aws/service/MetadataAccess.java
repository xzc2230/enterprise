package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.mapper.*;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;

import static com.ruoyi.aws.domain.AwsValues.*;

@Component
class MetadataAccess {
    final AwsProjectAccessService access;
    final FileFolderMapper folders;
    final FileObjectMapper files;
    final FileOperationTaskMapper tasks;

    final MetadataQueryMapper queries;
    private final MaintenanceJournal maintenance;

    MetadataAccess(MetadataQueryMapper queries, AwsProjectAccessService access, FileFolderMapper folders, FileObjectMapper files,
                   FileOperationTaskMapper tasks, MaintenanceJournal maintenance) {
        this.queries = queries;
        this.access = access;
        this.folders = folders;
        this.files = files;
        this.tasks = tasks;
        this.maintenance = maintenance;
    }

    static String actor() { return "user:" + LoginUser.required().userId(); }

    static String name(String value) {
        if (value == null || value.isBlank() || !value.equals(value.strip()) || value.codePointCount(0,value.length()) > 255
                || value.equals(".") || value.equals("..") || value.contains("/") || value.contains("\\")
                || value.codePoints().anyMatch(Character::isISOControl)) throw StorageFailure.invalidMetadata();
        return value;
    }

    static long id(Long value) {
        if (value == null || value < 1) throw StorageFailure.invalidMetadata();
        return value;
    }

    static void changed(int count) {
        if (count != 1) throw StorageFailure.metadataConflict();
    }

    StorageProject writable(long projectId) {
        return access.requireWritable(projectId, LoginUser.required());
    }

    void readable(long projectId) {
        access.requireReadable(projectId, LoginUser.required());
    }

    FileFolder lockFolder(long id) {
        FileFolder hint = folders.selectById(id(id));
        if (hint == null) throw StorageFailure.metadataMissing();
        writable(hint.getProjectId());
        FileFolder row = folders.selectByIdForUpdate(id);
        if (row == null) throw StorageFailure.metadataMissing();
        return row;
    }

    FileObject lockFile(long id) {
        FileObject hint = files.selectById(id(id));
        if (hint == null) throw StorageFailure.metadataMissing();
        writable(hint.getProjectId());
        FileObject row = files.selectByIdForUpdate(id);
        if (row == null) throw StorageFailure.metadataMissing();
        return row;
    }

    FileFolder target(long project, long target) {
        FileFolder row = folders.selectById(id(target));
        if (row == null) throw StorageFailure.metadataMissing();
        if (row.getProjectId() != project) {
            readable(row.getProjectId());
            throw StorageFailure.metadataConflict();
        }
        row = folders.selectByIdForUpdate(target);
        if (row == null || row.getStatus() != FolderStatus.ACTIVE) throw StorageFailure.metadataConflict();
        return row;
    }

    record Batch(long id, boolean replay, Instant now, boolean permanent) {
        Instant deadline() { return permanent ? now.plus(1,ChronoUnit.MICROS) : now.plus(30,ChronoUnit.DAYS); }
    }

    Batch batch(long project, long resource, String kind, String key, boolean permanent) {
        if (key == null || key.isBlank() || key.length() > 128) throw StorageFailure.invalidMetadata();
        String operation = (permanent ? "PERMANENT_DELETE_" : "RECYCLE_") + kind;
        String keyHash = hash(key);
        String payload = "{\"id\":" + resource + "}";
        String payloadHash = hash(payload);
        FileOperationTask existing = tasks.selectByIdentity(actor(),project,operation,keyHash);
        if (existing != null) {
            if (!payloadHash.equals(existing.getPayloadHash())) throw StorageFailure.metadataConflict();
            return new Batch(existing.getId(),true,existing.getOccurredAt(),permanent);
        }
        var task = new FileOperationTask();
        task.setMerchantNo(writable(project).getMerchantNo());
        task.setProjectId(project);
        task.setTaskType("RECYCLE");
        task.setOperation(operation);
        task.setSubjectId(actor());
        task.setBusinessId(resource);
        task.setKeyHash(keyHash);
        task.setPayloadHash(payloadHash);
        task.setPayload(payload);
        task.setStatus(TaskStatus.SUCCEEDED);
        task.setCreatedBy(actor());
        task.setResult(payload);
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        task.setOccurredAt(now);
        changed(tasks.insert(task));
        return new Batch(task.getId(),false,now,permanent);
    }

    void recycle(FileObject row, Batch batch) {
        long project=row.getProjectId(), file=row.getId();
        changed(files.recycle(project,file,batch.id(),batch.now(),batch.deadline(),actor()));
        if (batch.permanent()) {
            changed(files.beginPurge(project,file,batch.id(),batch.deadline(),actor()));
            maintenance.enqueue(MaintenanceJournal.Kind.FILE_PURGE,new MaintenanceJournal.Target(project,file,batch.id()));
        }
    }

    static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
