package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.UsageDaily;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface UsageDailyMapper {
    UsageDaily selectById(@Param("id") long id);

    List<UsageDaily> selectList(@Param("projectId") long projectId, @Param("usageDate") LocalDate usageDate);

    int insert(UsageDaily row);

    int update(UsageDaily row);
}
