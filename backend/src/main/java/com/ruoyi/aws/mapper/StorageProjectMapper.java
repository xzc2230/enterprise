package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.StorageProject;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface StorageProjectMapper {
    /** Lock both configurations and the project, then mark the target first-bound in the same transaction. */
    int rebindEmpty(@Param("id") long id, @Param("source") long source, @Param("target") long target,
                    @Param("version") long version, @Param("actor") String actor);

    /** Atomically switch the frozen inventory and project, and persist the owning claim’s switch receipt. */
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
