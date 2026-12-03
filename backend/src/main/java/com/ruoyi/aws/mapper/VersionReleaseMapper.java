package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.VersionRelease;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface VersionReleaseMapper {
    VersionRelease selectById(@Param("id") long id);
    VersionRelease selectByIdForUpdate(@Param("id") long id);

    List<VersionRelease> selectList(@Param("projectId") long projectId);

    record Filter(long projectId,String platform,String channel,long offset,int limit,String releaseType,String status) {
        public Filter(long projectId,String platform,String channel,long offset,int limit) {
            this(projectId,platform,channel,offset,limit,null,null);
        }
    }
    int softDeleteDraft(@Param("id") long id,@Param("actor") String actor);
    List<VersionRelease> page(Filter filter);
    long count(Filter filter);
    int offlineDimension(VersionRelease release);
    int auditRetirements(VersionRelease replacement);
    int advanceGeneration(@Param("id") long projectId);
    int auditTransition(@Param("release") VersionRelease release,@Param("prior") String prior,@Param("action") String action);

    int insert(VersionRelease row);

    /** Publication and offlining share the project row lock with membership and file lifecycle changes. */
    int update(VersionRelease row);
}
