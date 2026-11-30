package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.StorageProject;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface StorageProjectMapper {
    /** Lock both configurations and the project, then mark the target first-bound in the same transaction. */
    int rebindEmpty(@Param("id") long id, @Param("source") long source, @Param("target") long target,
                    @Param("version") long version, @Param("actor") String actor);

    /**
     * After verifying all destination objects, persist the successful task result and invoke both migration writes
     * under the source/target configuration and project locks. Roll back the transaction if the final CAS fails.
     * The immutable task payload binds sourceConfigId, targetConfigId and bindingVersion. Its result records verified.
     */
    int switchMigratedFiles(@Param("id") long id, @Param("source") long source, @Param("target") long target,
                            @Param("version") long version, @Param("taskId") long taskId,
                            @Param("claimVersion") long claimVersion, @Param("actor") String actor);

    /** Switch the project after all of its file bindings have reached the verified destination. */
    int completeMigration(@Param("id") long id, @Param("source") long source, @Param("target") long target,
                          @Param("version") long version, @Param("taskId") long taskId,
                          @Param("claimVersion") long claimVersion, @Param("actor") String actor);

    StorageProject selectById(@Param("id") long id);

    List<StorageProject> selectList(@Param("merchantNo") String merchantNo);

    int insert(StorageProject row);

    int update(StorageProject row);

    StorageProject selectByIdForUpdate(@Param("id") long id);

    long countByStorageConfigId(@Param("storageConfigId") long storageConfigId);
}
