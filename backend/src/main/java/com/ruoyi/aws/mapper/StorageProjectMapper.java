package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.StorageProject;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import org.springframework.transaction.annotation.Transactional;

public interface StorageProjectMapper {
    /** An unverified caller cannot change a project's storage membership. */
    default int rebindEmpty(long id, long source, long target, long version, String actor) {
        return 0;
    }

    /** Return the project count, independent of the configuration rows changed by the same statement. */
    @Transactional
    default int rebindEmpty(long id, long source, long target, long version, long expectedTargetConfigVersion, String actor) {
        return switchEmptyBinding(id, source, target, version, expectedTargetConfigVersion, actor) ? 1 : 0;
    }

    @Transactional
    boolean switchEmptyBinding(@Param("id") long id, @Param("source") long source, @Param("target") long target,
                               @Param("version") long version, @Param("expected") long expectedTargetConfigVersion,
                               @Param("actor") String actor);

    /** Atomically switch the frozen inventory and project, and persist the owning claim’s switch receipt. */
    int completeMigration(@Param("id") long id, @Param("source") long source, @Param("target") long target,
                          @Param("version") long version, @Param("taskId") long taskId,
                          @Param("claimVersion") long claimVersion, @Param("actor") String actor);

    StorageProject selectById(@Param("id") long id);

    List<StorageProject> selectList(@Param("merchantNo") String merchantNo);

    @Transactional
    default int insert(StorageProject row) {
        return insertVerified(row, null);
    }

    @Transactional
    default int insertProject(StorageProject row) {
        return insertVerified(row, null);
    }

    /** Consume the configuration version returned by verifyForBinding for this proposed project root. */
    @Transactional
    int insertVerified(@Param("project") StorageProject row, @Param("expected") Long expectedConfigVersion);

    int update(StorageProject row);

    StorageProject selectByIdForUpdate(@Param("id") long id);

    long countByStorageConfigId(@Param("storageConfigId") long storageConfigId);
}
