package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.DownloadRecord;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface DownloadRecordMapper {
    DownloadRecord selectById(@Param("id") long id);

    List<DownloadRecord> selectList(@Param("projectId") long projectId, @Param("requestDate") LocalDate requestDate);

    int insert(DownloadRecord row);

    int update(DownloadRecord row);
}
