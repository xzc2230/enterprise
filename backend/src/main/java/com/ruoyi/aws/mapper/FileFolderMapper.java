package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.FileFolder;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface FileFolderMapper {
    FileFolder selectById(@Param("id") long id);

    List<FileFolder> selectList(@Param("projectId") long projectId, @Param("parentId") Long parentId);

    int insert(FileFolder row);

    /** The caller holds the writable project's lock for the entire import commit. */
    int insertActiveBatch(@Param("rows") List<FileFolder> rows);

    int update(FileFolder row);

    int repairRootCache(@Param("projectId") long projectId, @Param("id") long id, @Param("actor") String actor);

    FileFolder selectByIdForUpdate(@Param("id") long id);

    List<FileFolder> selectRecycleBatch(@Param("projectId") long projectId, @Param("batchId") long batchId);
}
