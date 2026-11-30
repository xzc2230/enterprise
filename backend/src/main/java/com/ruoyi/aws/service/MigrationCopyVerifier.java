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

    /** Accept an existing provider-issued immutable target version. Ordinary targets use copy(). */
    public void record(long taskId,long generation,String worker,long fileId,String copiedVersion,String copiedEtag) {
        record(taskId,generation,worker,fileId,null,copiedVersion,copiedEtag);
    }

    public void record(long taskId,long generation,String worker,long fileId,String copiedKey,String copiedVersion,String copiedEtag) {
        migrate(taskId,generation,worker,fileId,new Publication(copiedKey,copiedVersion,copiedEtag));
    }

    /** Copy from the pinned source with the target writer, then seal and record both target addresses. */
    public void copy(long taskId,long generation,String worker,long fileId) {
        migrate(taskId,generation,worker,fileId,null);
    }

    private record Stage(PublicationLocations.Plan plan,Publication receipt) {}

    private void migrate(long taskId,long generation,String worker,long fileId,Publication supplied) {
        var task=tasks.selectById(taskId);
        var file=files.selectById(fileId);
        if (task==null || file==null || !"STORAGE_MIGRATE".equals(task.getTaskType()) || task.getStatus()!=TaskStatus.RUNNING
                || task.getClaimVersion()!=generation || !worker.equals(task.getUpdatedBy()) || !Objects.equals(task.getProjectId(),file.getProjectId()))
            throw StorageFailure.metadataConflict();
        long destination;
        try {
            var pin=json.readTree(task.getPayload());
            if (pin.path("sourceStorageConfigId").asLong(pin.path("sourceConfigId").asLong())!=file.getStorageConfigId())
                throw StorageFailure.metadataConflict();
            destination=pin.path("targetStorageConfigId").asLong(pin.path("targetConfigId").asLong());
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { throw new IllegalStateException("Invalid migration receipt",invalid); }
        var target=configs.selectById(destination);
        if (target==null) throw StorageFailure.metadataConflict();
        Runnable checkOwner=()->{
            if (tasks.renewMigration(taskId,generation,worker)!=1) throw StorageFailure.metadataConflict();
        };
        Runnable renew=()->transaction.executeWithoutResult(status->checkOwner.run());
        renew.run();
        Stage stage;
        if (supplied==null) {
            var source=configs.selectById(file.getStorageConfigId());
            boolean retained=switch(file.getStatus()) {
                case AVAILABLE,RECYCLED,DELETING -> true;
                case FAILED -> file.getFailureKind()==AwsValues.FailureKind.RECONCILIATION;
                default -> false;
            };
            if (source==null || file.getOrigin()!=AwsValues.FileOrigin.S3 || !retained
                    || source.getVerifiedAccountId()==null || target.getVerifiedAccountId()==null)
                throw StorageFailure.metadataConflict();
            var intent=transaction.execute(status->{
                checkOwner.run();
                locations.rememberCurrent(file);
                return locations.plan(file,target.getId(),PublicationLocations.Purpose.STAGE,taskId,generation,
                        file.readKey(),file.getObjectVersionId(),file.getEtag(),null);
            });
            stage=new Stage(intent,locations.publish(s3,source,target,file,intent,renew));
        } else {
            String key=supplied.key()==null ? file.readKey() : supplied.key();
            if (!key.equals(file.readKey()) && !key.equals(file.getObjectKey())) throw StorageFailure.metadataConflict();
            if (!S3ObjectGateway.immutableVersion(supplied.version()) || supplied.version().isBlank() || supplied.version().length()>1024
                    || supplied.etag()==null || supplied.etag().isBlank() || supplied.etag().length()>256)
                throw new S3ObjectGateway.IntegrityFailure();
            // Register the exact immutable-version alias before HEAD so competing observations use one nonce.
            var alias=transaction.execute(status->{
                checkOwner.run();
                locations.rememberCurrent(file);
                return locations.plan(file,destination,PublicationLocations.Purpose.MIGRATION,taskId,generation,key,
                        supplied.version(),supplied.etag(),key);
            });
            stage=new Stage(alias,new Publication(key,supplied.version(),supplied.etag()));
        }
        String physical=stage.receipt.key();
        S3ObjectGateway.CopyEvidence verified;
        try {
            verified=s3.inspectMigrationCopy(target,file,physical,stage.receipt.version(),stage.receipt.etag());
        } catch (S3ObjectGateway.IntegrityFailure | S3ObjectGateway.UnprovenVersion mismatch) {
            locations.quarantine(stage.plan,stage.receipt);
            throw mismatch;
        }
        if (supplied!=null && !verified.versioned()) throw StorageFailure.metadataConflict();
        var plan=supplied!=null ? stage.plan : transaction.execute(status->{
            checkOwner.run();
            return locations.plan(file,target.getId(),PublicationLocations.Purpose.MIGRATION,taskId,generation,physical,
                    verified.version(),verified.etag(),verified.versioned() ? physical : null);
        });
        Publication read=verified.versioned() ? new Publication(physical,verified.version(),verified.etag())
                : locations.publish(s3,target,file,plan,renew);
        s3.verifyBrowserPublication(target,file,read);
        transaction.executeWithoutResult(status->{
            checkOwner.run();
            if (supplied==null) locations.ready(stage.plan,stage.receipt);
            locations.ready(plan,read);
            if (tasks.recordMigrationLocation(taskId,generation,worker,fileId,file.getObjectVersionId(),
                    read.version(),read.etag(),verified.versioned(),physical,read.key(),verified.etag(),verified.version())==0)
                throw StorageFailure.metadataConflict();
        });
    }
}
