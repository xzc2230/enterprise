package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface AwsStorageConfigMapper {
    String routeIdentity(@Param("id") long id);
    AwsStorageConfig selectById(@Param("id") long id);

    List<AwsStorageConfig> selectList(@Param("status") EnabledStatus status);

    int insert(AwsStorageConfig row);

    int update(AwsStorageConfig row);

    record ProbePrefix(long projectId,long bindingVersion,String prefix,boolean exactDirectory) {}
    record ProbeProject(long id,boolean authorized) {}
    List<ProbeProject> lockCleanupProjects(@Param("id") long id,@Param("user") long user,
            @Param("retained") List<Long> retained,@Param("includeCleaned") boolean includeCleaned);
    boolean legacyJournalWithinScope(@Param("id") long id,@Param("user") long user);
    boolean hasMisplacedCleanupKey(@Param("id") long id);
    List<ProbePrefix> cleanupProbePrefixes(@Param("id") long id,@Param("user") long user);

    int updateAfterCleanupProof(AwsStorageConfig row);
    int recordCleanupVerification(@Param("id") long id,@Param("generation") long generation,@Param("actor") String actor,@Param("scope") String scope);
    int grantCleanupReplacement(@Param("id") long id,@Param("generation") long generation,@Param("directories") String directories,@Param("user") long user);
    AwsStorageConfig selectCleanupReplacement(@Param("file") long file,@Param("id") long id,
            @Param("operation") String operation,@Param("generation") long generation);

    int captureCleanupRoute(@Param("id") long id);
    Long capturedGeneration(@Param("id") long id);

    AwsStorageConfig selectCleanupRoute(@Param("id") long id,@Param("generation") long generation);

    AwsStorageConfig selectByIdForUpdate(@Param("id") long id);

    AwsStorageConfig selectVisible(@Param("id") long id, @Param("user") long user, @Param("write") boolean write);
    List<AwsStorageConfig> listVisible(@Param("user") long user, @Param("offset") long offset, @Param("limit") int limit);
    long countVisible(@Param("user") long user);
    int deleteUnused(@Param("id") long id);
    int recordTest(AwsStorageConfig row);
}
