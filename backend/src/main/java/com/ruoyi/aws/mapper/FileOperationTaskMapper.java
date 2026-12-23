package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.AwsValues.TaskStatus;
import com.ruoyi.aws.domain.FileOperationTask;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface FileOperationTaskMapper {
    int expediteFailedUploadCleanup(@Param("projectId") long projectId,@Param("fileId") long fileId);
    /** Requeue an alert after an authorized operator supplies the reviewed version and a redacted reason. */
    int requeueReviewedStorageMigration(@Param("id") long id, @Param("version") long version,
                                       @Param("operator") String operator, @Param("reason") String reason);

    /** Retire obsolete work after verifying the observed owner/version and, for RUNNING, lease expiry. */
    default int retireObsoleteMigration(long id,long version,String expectedWorker,String actor) {
        return retireObsoleteMigration(new RetirementClaim(id,version,expectedWorker),actor)>0 ? 1 : 0;
    }

    record RetirementClaim(long id,long version,String worker) {}
    /** One SQL update retires a claimed task and schedules every uninstalled controlled copy. */
    int retireObsoleteMigration(@Param("claim") RetirementClaim claim,@Param("actor") String actor);
    List<RetirementClaim> selectRetirableClaims(@Param("limit") int limit);

    @org.springframework.transaction.annotation.Transactional
    default int retireObsoleteMigrationBatch(int limit,String actor) {
        int retired=0;
        for (var claim:selectRetirableClaims(Math.clamp(limit,0,100)))
            if (retireObsoleteMigration(claim,actor)>0) retired++;
        return retired;
    }

    int reconcileExpiredUploadFreeze(@Param("project") long project,@Param("id") long id,@Param("version") long version);

    /** Persist the verified target of a copy made by this migration generation. */
    default int recordMigrationFileVersion(long id,long version,String worker,long fileId,String sourceVersion,String targetVersion,
                                           String etag,boolean targetVersioned) {
        if (!targetVersioned) return 0;
        return recordMigrationLocation(id,version,worker,fileId,sourceVersion,targetVersion,etag,true,null,null,etag,targetVersion);
    }

    int recordMigrationLocation(@Param("id") long id,@Param("version") long version,@Param("worker") String worker,
                                   @Param("fileId") long fileId,@Param("sourceVersion") String sourceVersion,
                                   @Param("targetVersion") String targetVersion,@Param("etag") String etag,@Param("targetVersioned") boolean targetVersioned,
                                   @Param("physical") String physical,@Param("readKey") String readKey,
                                   @Param("physicalEtag") String physicalEtag,@Param("physicalVersion") String physicalVersion);

    int renewMigration(@Param("id") long id,@Param("version") long version,@Param("worker") String worker);

    /** Record completed external verification under this worker’s live migration claim. */
    int verifyStorageMigration(@Param("id") long id, @Param("version") long version, @Param("worker") String worker);

    /** Finish a switched task; a reclaimed worker can finish from its durable switch receipt. */
    int finishStorageMigration(@Param("id") long id, @Param("version") long version, @Param("worker") String worker);

    int releaseStorageMigration(@Param("id") long id, @Param("version") long version, @Param("worker") String worker,
                                @Param("status") TaskStatus status, @Param("retryAt") Instant retryAt,
                                @Param("error") String error);

    /** For a migration, the worker identity and claim version own the inventory freeze until release or completion. */
    int claim(@Param("id") long id, @Param("expectedVersion") long expectedVersion,
              @Param("now") Instant now, @Param("leaseUntil") Instant leaseUntil, @Param("actor") String actor);

    FileOperationTask selectById(@Param("id") long id);

    List<FileOperationTask> selectList(@Param("projectId") long projectId);

    int insert(FileOperationTask row);
    int insertLegacyCacheEviction(FileOperationTask row);

    int update(FileOperationTask row);

    FileOperationTask selectByIdentity(
            @Param("subjectId") String subjectId,
            @Param("projectId") long projectId,
            @Param("operation") String operation,
            @Param("keyHash") String keyHash);

    List<FileOperationTask> selectDueForUpdate(@Param("now") Instant now, @Param("limit") int limit);
}
