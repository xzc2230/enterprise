package com.ruoyi.version.service;

import com.ruoyi.version.domain.VersionMerchant;

import java.util.List;

public interface IVersionMerchantService {

    VersionMerchant selectById(Long id);

    List<VersionMerchant> selectList(VersionMerchant query);

    int insert(VersionMerchant entity);

    int update(VersionMerchant entity);

    int deleteByIds(Long[] ids);
}
