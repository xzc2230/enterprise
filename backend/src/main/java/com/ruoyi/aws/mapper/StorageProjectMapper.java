package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.StorageProject;
import java.util.List;
import org.apache.ibatis.annotations.Param;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

public interface StorageProjectMapper {
    /** Return the number of projects rebound, independent of the configuration rows updated in the same statement. */
    default int rebindEmpty(long id, long source, long target, long version, String actor) {
        return switchEmptyBinding(id, source, target, version, actor) ? 1 : 0;
    }

    boolean switchEmptyBinding(@Param("id") long id, @Param("source") long source, @Param("target") long target,
                               @Param("version") long version, @Param("actor") String actor);

    /** Atomically switch the frozen inventory and project, and persist the owning claim’s switch receipt. */
    int completeMigration(@Param("id") long id, @Param("source") long source, @Param("target") long target,
                          @Param("version") long version, @Param("taskId") long taskId,
                          @Param("claimVersion") long claimVersion, @Param("actor") String actor);

    StorageProject selectById(@Param("id") long id);

    List<StorageProject> selectList(@Param("merchantNo") String merchantNo);

    @Transactional
    default int insert(StorageProject row) {
        recordFirstBinding(row.getStorageConfigId());
        int inserted = insertProject(row);
        if (inserted == 0) {
            throw new DataIntegrityViolationException("A project requires an existing storage configuration");
        }
        return inserted;
    }

    int recordFirstBinding(@Param("id") Long id);

    int insertProject(StorageProject row);

    int update(StorageProject row);

    StorageProject selectByIdForUpdate(@Param("id") long id);

    long countByStorageConfigId(@Param("storageConfigId") long storageConfigId);
}
