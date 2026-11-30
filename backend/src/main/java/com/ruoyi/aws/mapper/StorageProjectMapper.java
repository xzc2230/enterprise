package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.StorageProject;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface StorageProjectMapper {
    StorageProject selectById(@Param("id") long id);

    List<StorageProject> selectList(@Param("merchantNo") String merchantNo);

    int insert(StorageProject row);

    int update(StorageProject row);

    StorageProject selectByIdForUpdate(@Param("id") long id);

    long countByStorageConfigId(@Param("storageConfigId") long storageConfigId);
}
