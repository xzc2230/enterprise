package com.ruoyi.version.mapper;

import com.ruoyi.version.domain.VersionConfig;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface VersionConfigMapper {

    VersionConfig selectById(Long id);

    List<VersionConfig> selectList(VersionConfig query);

    long clientSource(@Param("merchantNo") String merchantNo);
    com.ruoyi.version.domain.vo.VersionReadSource clientState(@Param("merchantNo") String merchantNo,
            @Param("platform") String platform,@Param("channel") String channel);
    List<VersionConfig> selectClientReleases(@Param("merchantNo") String merchantNo,@Param("source") long source,
                                             @Param("platform") String platform,@Param("channel") String channel);

    List<VersionConfig> selectPublishedByDimension(@Param("merchantNo") String merchantNo,
                                                   @Param("platform") String platform,
                                                   @Param("channel") String channel);

    int insert(VersionConfig entity);

    int update(VersionConfig entity);

    int deleteByIds(Long[] ids);

    int offlinePublished(@Param("merchantNo") String merchantNo,
                         @Param("platform") String platform,
                         @Param("channel") String channel,
                         @Param("configType") String configType,
                         @Param("excludeId") Long excludeId,
                         @Param("updateBy") String updateBy);
}
