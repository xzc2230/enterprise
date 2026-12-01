package com.ruoyi.version.service.impl;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.StringUtils;
import com.ruoyi.version.constant.VersionConstants;
import com.ruoyi.version.domain.VersionMerchant;
import com.ruoyi.version.mapper.VersionMerchantMapper;
import com.ruoyi.version.service.IVersionMerchantService;
import com.ruoyi.version.service.VersionCacheService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class VersionMerchantServiceImpl implements IVersionMerchantService {

    private final VersionMerchantMapper merchantMapper;
    private final VersionCacheService cacheService;

    public VersionMerchantServiceImpl(VersionMerchantMapper merchantMapper, VersionCacheService cacheService) {
        this.merchantMapper = merchantMapper;
        this.cacheService = cacheService;
    }

    @Override
    public VersionMerchant selectById(Long id) {
        return merchantMapper.selectById(id);
    }

    @Override
    public List<VersionMerchant> selectList(VersionMerchant query) {
        return merchantMapper.selectList(query);
    }

    @Override
    @Transactional
    public int insert(VersionMerchant entity) {
        validateMerchant(entity);
        if (merchantMapper.selectByMerchantNo(entity.getMerchantNo()) != null) {
            throw new ServiceException("商户号已存在");
        }
        if (StringUtils.isEmpty(entity.getVersionApiPath())) {
            entity.setVersionApiPath("/api/v1/version");
        }
        if (entity.getStatus() == null) {
            entity.setStatus(VersionConstants.MERCHANT_ENABLED);
        }
        int rows=merchantMapper.insert(entity);
        evictAfterCommit(entity.getMerchantNo());
        return rows;
    }

    @Override
    @Transactional
    public int update(VersionMerchant entity) {
        validateMerchant(entity);
        VersionMerchant existing = merchantMapper.selectById(entity.getId());
        if (existing == null) {
            throw new ServiceException("商户配置不存在");
        }
        if (!existing.getMerchantNo().equals(entity.getMerchantNo())) {
            if (merchantMapper.selectByMerchantNo(entity.getMerchantNo()) != null) {
                throw new ServiceException("商户号已存在");
            }
        }
        int rows = merchantMapper.update(entity);
        evictAfterCommit(existing.getMerchantNo());
        if (!existing.getMerchantNo().equals(entity.getMerchantNo())) {
            evictAfterCommit(entity.getMerchantNo());
        }
        return rows;
    }

    @Override
    @Transactional
    public int deleteByIds(Long[] ids) {
        for (Long id : ids) {
            VersionMerchant merchant = merchantMapper.selectById(id);
            if (merchant == null) {
                continue;
            }
            if (merchantMapper.countConfigByMerchantNo(merchant.getMerchantNo()) > 0) {
                throw new ServiceException("商户[" + merchant.getMerchantNo() + "]存在版本配置，无法删除");
            }
            evictAfterCommit(merchant.getMerchantNo());
        }
        return merchantMapper.deleteByIds(ids);
    }

    private void evictAfterCommit(String merchant) {
        cacheService.afterCommit(()->{
            cacheService.evictAllClientVersionsByMerchant(merchant);
            cacheService.evictMerchant(merchant);
        });
    }

    private void validateMerchant(VersionMerchant entity) {
        if (StringUtils.isEmpty(entity.getMerchantNo())) {
            throw new ServiceException("商户号不能为空");
        }
        if (StringUtils.isNotEmpty(entity.getVersionApiPath()) && !entity.getVersionApiPath().startsWith("/")) {
            throw new ServiceException("接口路径必须以 / 开头");
        }
    }
}
