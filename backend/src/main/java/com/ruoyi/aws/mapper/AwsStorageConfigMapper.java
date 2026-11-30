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
