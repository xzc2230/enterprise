package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.domain.StorageProject;
import com.ruoyi.aws.dto.ProjectResponse;
import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface ProjectManagementMapper {
    boolean hasLegacyProject(String merchant);
    String scopedMerchant(@Param("merchant") String merchant, @Param("user") long user, @Param("lock") boolean lock);
    StorageProject scopedProject(@Param("id") long id, @Param("user") long user, @Param("lock") boolean lock);
    EnabledStatus lockBindingGrants(@Param("id") long configId, @Param("user") long user);
    StorageProject uploadRecoveryProject(@Param("sessionId") long sessionId);
    boolean frozen(long id);
    boolean bindingLocked(long id);
    boolean duplicate(@Param("merchant") String merchant, @Param("code") String code);
    ProjectResponse detail(long id);
    List<ProjectResponse> page(@Param("merchant") String merchant, @Param("user") long user,
                               @Param("offset") long offset, @Param("limit") int limit);
    long count(@Param("merchant") String merchant, @Param("user") long user);
    int saveCurrency(@Param("project") StorageProject project, @Param("month") LocalDate month,
                     @Param("currency") String currency, @Param("actor") String actor);
    boolean overlapsBill(@Param("id") long id, @Param("from") LocalDate from, @Param("until") LocalDate until);
    int retireMembership(@Param("id") long configId);
    int deleteCurrencyHistory(long id);
    int deleteLeafFolders(long id);
    int deleteScopes(long id);
    int deleteProject(long id);
}
