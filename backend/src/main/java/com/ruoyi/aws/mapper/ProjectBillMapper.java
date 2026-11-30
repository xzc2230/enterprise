package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.ProjectBill;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface ProjectBillMapper {
    ProjectBill selectById(@Param("id") long id);

    List<ProjectBill> selectList(@Param("projectId") long projectId);

    int insert(ProjectBill row);

    int update(ProjectBill row);

    ProjectBill selectByIdForUpdate(@Param("id") long id);

    long countCoveringDate(@Param("projectId") long projectId, @Param("date") LocalDate date);
}
