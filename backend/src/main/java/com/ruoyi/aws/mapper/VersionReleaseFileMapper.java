package com.ruoyi.aws.mapper;

import com.ruoyi.aws.domain.AwsValues.FileRole;
import com.ruoyi.aws.domain.VersionReleaseFile;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface VersionReleaseFileMapper {
    VersionReleaseFile selectById(
            @Param("releaseId") long releaseId,
            @Param("fileId") long fileId,
            @Param("fileRole") FileRole fileRole);

    List<VersionReleaseFile> selectList(@Param("releaseId") long releaseId);

    int insert(VersionReleaseFile row);

    int update(VersionReleaseFile row);

    long countReferences(@Param("fileId") long fileId);

    long countPublishedReferences(@Param("fileId") long fileId);
}
