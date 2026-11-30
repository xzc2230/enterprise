package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.ProjectBillDetail;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface ProjectBillDetailMapper {
    ProjectBillDetail selectById(@Param("id") long id);

    List<ProjectBillDetail> selectList(@Param("billId") long billId);

    int insert(ProjectBillDetail row);

    int update(ProjectBillDetail row);
}
