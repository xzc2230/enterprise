package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.AwsValues.TaskStatus;
import com.ruoyi.aws.mapper.*;
import com.ruoyi.aws.storage.S3ObjectGateway;
import java.util.Objects;
import org.springframework.stereotype.Service;

/** Worker entry point after a successful server-side copy to the claimed destination. */
@Service
public class MigrationCopyVerifier {
    private final FileOperationTaskMapper tasks;
    private final FileObjectMapper files;
    private final AwsStorageConfigMapper configs;
    private final S3ObjectGateway s3;
    private final ObjectMapper json;
    private final org.springframework.transaction.support.TransactionTemplate transaction;

    public MigrationCopyVerifier(FileOperationTaskMapper tasks,FileObjectMapper files,AwsStorageConfigMapper configs,
                                S3ObjectGateway s3,ObjectMapper json,org.springframework.transaction.PlatformTransactionManager manager) {
        this.tasks=tasks; this.files=files; this.configs=configs; this.s3=s3; this.json=json;
        this.transaction=new org.springframework.transaction.support.TransactionTemplate(manager);
    }

    public void record(long taskId,long generation,String worker,long fileId,String copiedVersion,String copiedEtag) {
        var task=tasks.selectById(taskId);
        var file=files.selectById(fileId);
        if (task==null || file==null || !"STORAGE_MIGRATE".equals(task.getTaskType()) || task.getStatus()!=TaskStatus.RUNNING
                || task.getClaimVersion()!=generation || !worker.equals(task.getUpdatedBy()) || !Objects.equals(task.getProjectId(),file.getProjectId()))
            throw StorageFailure.metadataConflict();
        long destination;
        try {
            var pin=json.readTree(task.getPayload());
            destination=pin.path("targetStorageConfigId").asLong(pin.path("targetConfigId").asLong());
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { throw new IllegalStateException("Invalid migration receipt",invalid); }
        var target=configs.selectById(destination);
        if (target==null) throw StorageFailure.metadataConflict();
        var verified=s3.inspectMigrationCopy(target,file,copiedVersion,copiedEtag);
        // The SQL write also checks the active lease, source version, destination identity and route generation.
        transaction.executeWithoutResult(status->{
            if (tasks.recordMigrationFileVersion(taskId,generation,worker,fileId,file.getObjectVersionId(),
                    verified.version(),verified.etag(),verified.versioned())==0) throw StorageFailure.metadataConflict();
        });
    }
}
