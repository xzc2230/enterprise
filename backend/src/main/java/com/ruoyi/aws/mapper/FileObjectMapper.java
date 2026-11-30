package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.FileObject;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface FileObjectMapper {
    FileObject selectById(@Param("id") long id);

    List<FileObject> selectList(@Param("projectId") long projectId, @Param("folderId") long folderId);

    int insert(FileObject row);

    int update(FileObject row);

    FileObject selectByIdForUpdate(@Param("id") long id);

    List<FileObject> selectRecycleBatch(@Param("projectId") long projectId, @Param("batchId") long batchId);

    int restoreFromBatch(
            @Param("projectId") long projectId,
            @Param("fileId") long fileId,
            @Param("batchId") long batchId,
            @Param("actor") String actor);
}
