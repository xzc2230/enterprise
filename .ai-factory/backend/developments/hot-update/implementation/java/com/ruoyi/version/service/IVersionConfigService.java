package com.ruoyi.version.service;

import com.ruoyi.version.domain.VersionConfig;
import com.ruoyi.version.domain.vo.ClientVersionResponse;

import java.util.List;

public interface IVersionConfigService {

    VersionConfig selectById(Long id);

    List<VersionConfig> selectList(VersionConfig query);

    int insert(VersionConfig entity);

    int update(VersionConfig entity);

    int deleteByIds(Long[] ids);

    int publish(Long id, String updateBy);

    Long copy(Long id);

    ClientVersionResponse getClientVersion(String merchantNo, String platform, String channel);
}
