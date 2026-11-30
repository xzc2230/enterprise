package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.FileOperationTask;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface FileOperationTaskMapper {
    int claim(@Param("id") long id, @Param("expectedVersion") long expectedVersion,
              @Param("now") Instant now, @Param("leaseUntil") Instant leaseUntil, @Param("actor") String actor);

    FileOperationTask selectById(@Param("id") long id);

    List<FileOperationTask> selectList(@Param("projectId") long projectId);

    int insert(FileOperationTask row);

    int update(FileOperationTask row);

    FileOperationTask selectByIdentity(
            @Param("subjectId") String subjectId,
            @Param("projectId") long projectId,
            @Param("operation") String operation,
            @Param("keyHash") String keyHash);

    List<FileOperationTask> selectDueForUpdate(@Param("now") Instant now, @Param("limit") int limit);
}
