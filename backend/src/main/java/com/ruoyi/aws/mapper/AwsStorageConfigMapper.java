package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface AwsStorageConfigMapper {
    AwsStorageConfig selectById(@Param("id") long id);

    List<AwsStorageConfig> selectList(@Param("status") EnabledStatus status);

    int insert(AwsStorageConfig row);

    int update(AwsStorageConfig row);

    AwsStorageConfig selectByIdForUpdate(@Param("id") long id);
}
