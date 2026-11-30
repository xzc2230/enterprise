package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.domain.AwsValues.TaskStatus;
import com.ruoyi.aws.mapper.*;
import com.ruoyi.aws.storage.S3ObjectGateway;
import com.ruoyi.aws.storage.S3ObjectGateway.Publication;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Verifies and seals the actual target copy before making it eligible for cutover. */
@Service
public class MigrationCopyVerifier {
    private final FileOperationTaskMapper tasks;
    private final FileObjectMapper files;
    private final AwsStorageConfigMapper configs;
    private final S3ObjectGateway s3;
    private final ObjectMapper json;
    private final PublicationLocations locations;
    private final TransactionTemplate transaction;

    public MigrationCopyVerifier(FileOperationTaskMapper tasks,FileObjectMapper files,AwsStorageConfigMapper configs,
                                S3ObjectGateway s3,ObjectMapper json,PlatformTransactionManager manager,PublicationLocations locations) {
        this.tasks=tasks; this.files=files; this.configs=configs; this.s3=s3; this.json=json;
        this.transaction=new TransactionTemplate(manager); this.locations=locations;
        transaction.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public void record(long taskId,long generation,String worker,long fileId,String copiedVersion,String copiedEtag) {
        record(taskId,generation,worker,fileId,null,copiedVersion,copiedEtag);
    }

    public void record(long taskId,long generation,String worker,long fileId,String copiedKey,String copiedVersion,String copiedEtag) {
        var task=tasks.selectById(taskId);
        var file=files.selectById(fileId);
        if (task==null || file==null || !"STORAGE_MIGRATE".equals(task.getTaskType()) || task.getStatus()!=TaskStatus.RUNNING
                || task.getClaimVersion()!=generation || !worker.equals(task.getUpdatedBy()) || !Objects.equals(task.getProjectId(),file.getProjectId()))
            throw StorageFailure.metadataConflict();
        String physical=copiedKey==null ? file.readKey() : copiedKey;
        if (!physical.equals(file.readKey()) && !physical.equals(file.getObjectKey())) throw StorageFailure.metadataConflict();
        long destination;
        try {
            var pin=json.readTree(task.getPayload());
            destination=pin.path("targetStorageConfigId").asLong(pin.path("targetConfigId").asLong());
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { throw new IllegalStateException("Invalid migration receipt",invalid); }
        var target=configs.selectById(destination);
        if (target==null) throw StorageFailure.metadataConflict();
        Runnable checkOwner=()->{
            if (tasks.renewMigration(taskId,generation,worker)!=1) throw StorageFailure.metadataConflict();
        };
        Runnable renew=()->transaction.executeWithoutResult(status->checkOwner.run());
        renew.run();
        var verified=s3.inspectMigrationCopy(target,file,physical,copiedVersion,copiedEtag);
        var plan=transaction.execute(status->{
            checkOwner.run();
            locations.rememberCurrent(file);
            return locations.plan(file,target.getId(),PublicationLocations.Purpose.MIGRATION,taskId,generation,physical,
                    verified.version(),verified.etag(),verified.versioned() ? physical : null);
        });
        Publication read=verified.versioned() ? new Publication(physical,verified.version(),verified.etag())
                : s3.publishSnapshot(target,file,physical,verified.version(),verified.etag(),plan.readKey(),renew);
        s3.verifyBrowserPublication(target,file,read);
        transaction.executeWithoutResult(status->{
            checkOwner.run();
            locations.ready(plan,read);
            if (tasks.recordMigrationLocation(taskId,generation,worker,fileId,file.getObjectVersionId(),
                    read.version(),read.etag(),verified.versioned(),physical,read.key(),verified.etag(),verified.version())==0)
                throw StorageFailure.metadataConflict();
        });
    }
}
