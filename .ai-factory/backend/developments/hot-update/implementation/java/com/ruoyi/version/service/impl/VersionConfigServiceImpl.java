package com.ruoyi.version.service.impl;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.StringUtils;
import com.ruoyi.version.constant.VersionConstants;
import com.ruoyi.version.domain.VersionConfig;
import com.ruoyi.version.domain.VersionMerchant;
import com.ruoyi.version.domain.vo.ClientVersionResponse;
import com.ruoyi.version.mapper.VersionConfigMapper;
import com.ruoyi.version.mapper.VersionMerchantMapper;
import com.ruoyi.version.service.IVersionConfigService;
import com.ruoyi.version.service.VersionCacheService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.List;

@Service
public class VersionConfigServiceImpl implements IVersionConfigService {

    private final VersionConfigMapper configMapper;
    private final VersionMerchantMapper merchantMapper;
    private final VersionCacheService cacheService;

    public VersionConfigServiceImpl(VersionConfigMapper configMapper,
                                    VersionMerchantMapper merchantMapper,
                                    VersionCacheService cacheService) {
        this.configMapper = configMapper;
        this.merchantMapper = merchantMapper;
        this.cacheService = cacheService;
    }

    @Override
    public VersionConfig selectById(Long id) {
        return configMapper.selectById(id);
    }

    @Override
    public List<VersionConfig> selectList(VersionConfig query) {
        return configMapper.selectList(query);
    }

    @Override
    public int insert(VersionConfig entity) {
        validateConfig(entity, true);
        entity.setStatus(VersionConstants.STATUS_DRAFT);
        return configMapper.insert(entity);
    }

    @Override
    public int update(VersionConfig entity) {
        VersionConfig existing = configMapper.selectById(entity.getId());
        if (existing == null) {
            throw new ServiceException("版本配置不存在");
        }
        if (VersionConstants.STATUS_PUBLISHED.equals(existing.getStatus())) {
            entity.setVersion(existing.getVersion());
            entity.setMinVersion(existing.getMinVersion());
            entity.setForceUpdate(existing.getForceUpdate());
            entity.setDownloadUrl(existing.getDownloadUrl());
            entity.setManifestUrl(existing.getManifestUrl());
            entity.setFileMd5(existing.getFileMd5());
            entity.setFileSize(existing.getFileSize());
            entity.setRedirectToStore(existing.getRedirectToStore());
            entity.setMerchantNo(existing.getMerchantNo());
            entity.setPlatform(existing.getPlatform());
            entity.setChannel(existing.getChannel());
            entity.setConfigType(existing.getConfigType());
        } else {
            validateConfig(entity, false);
        }
        int rows = configMapper.update(entity);
        evictCache(existing);
        return rows;
    }

    @Override
    public int deleteByIds(Long[] ids) {
        for (Long id : ids) {
            VersionConfig config = configMapper.selectById(id);
            if (config == null) {
                continue;
            }
            if (!VersionConstants.STATUS_DRAFT.equals(config.getStatus())) {
                throw new ServiceException("仅草稿可删除");
            }
        }
        return configMapper.deleteByIds(ids);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int publish(Long id, String updateBy) {
        VersionConfig config = configMapper.selectById(id);
        if (config == null) {
            throw new ServiceException("配置不存在");
        }
        if (!VersionConstants.STATUS_DRAFT.equals(config.getStatus())) {
            throw new ServiceException("仅草稿可发布");
        }
        validatePublishRequired(config);

        configMapper.offlinePublished(
                config.getMerchantNo(),
                config.getPlatform(),
                config.getChannel(),
                config.getConfigType(),
                config.getId(),
                updateBy);

        config.setStatus(VersionConstants.STATUS_PUBLISHED);
        config.setPublishTime(new Date());
        config.setUpdateBy(updateBy);
        int rows = configMapper.update(config);
        evictCache(config);
        return rows;
    }

    @Override
    public Long copy(Long id) {
        VersionConfig source = configMapper.selectById(id);
        if (source == null) {
            throw new ServiceException("配置不存在");
        }
        VersionConfig copy = new VersionConfig();
        copy.setMerchantNo(source.getMerchantNo());
        copy.setPlatform(source.getPlatform());
        copy.setChannel(source.getChannel());
        copy.setConfigType(source.getConfigType());
        copy.setVersion(source.getVersion());
        copy.setMinVersion(source.getMinVersion());
        copy.setForceUpdate(source.getForceUpdate());
        copy.setDownloadUrl(source.getDownloadUrl());
        copy.setManifestUrl(source.getManifestUrl());
        copy.setFileMd5(source.getFileMd5());
        copy.setFileSize(source.getFileSize());
        copy.setTitle(source.getTitle());
        copy.setContent(source.getContent());
        copy.setRedirectToStore(source.getRedirectToStore());
        copy.setStatus(VersionConstants.STATUS_DRAFT);
        copy.setCreateBy(source.getCreateBy());
        copy.setUpdateBy(source.getUpdateBy());
        configMapper.insert(copy);
        return copy.getId();
    }

    @Override
    public ClientVersionResponse getClientVersion(String merchantNo, String platform, String channel) {
        if (StringUtils.isAnyBlank(merchantNo, platform, channel)) {
            throw new ServiceException("参数不完整");
        }

        ClientVersionResponse cached = cacheService.getClientVersion(merchantNo, platform, channel);
        if (cached != null) {
            return cached;
        }

        VersionMerchant merchant = merchantMapper.selectByMerchantNo(merchantNo);
        if (merchant == null || !Integer.valueOf(VersionConstants.MERCHANT_ENABLED).equals(merchant.getStatus())) {
            throw new ServiceException("商户不可用");
        }

        List<VersionConfig> published = configMapper.selectPublishedByDimension(merchantNo, platform, channel);
        ClientVersionResponse response = buildClientResponse(published);
        cacheService.setClientVersion(merchantNo, platform, channel, response);
        return response;
    }

    private ClientVersionResponse buildClientResponse(List<VersionConfig> published) {
        ClientVersionResponse response = new ClientVersionResponse();
        for (VersionConfig config : published) {
            if (VersionConstants.CONFIG_TYPE_PACKAGE.equals(config.getConfigType())) {
                ClientVersionResponse.PackageVersion pkg = new ClientVersionResponse.PackageVersion();
                pkg.setVersion(config.getVersion());
                pkg.setMinVersion(config.getMinVersion());
                pkg.setForce(Boolean.TRUE.equals(config.getForceUpdate()));
                pkg.setUrl(config.getDownloadUrl());
                pkg.setMd5(config.getFileMd5());
                pkg.setSize(config.getFileSize());
                pkg.setTitle(config.getTitle());
                pkg.setContent(config.getContent());
                pkg.setRedirectToStore(Boolean.TRUE.equals(config.getRedirectToStore()));
                response.setPackageInfo(pkg);
            } else if (VersionConstants.CONFIG_TYPE_HOT.equals(config.getConfigType())) {
                ClientVersionResponse.HotVersion hot = new ClientVersionResponse.HotVersion();
                hot.setVersion(config.getVersion());
                hot.setForce(Boolean.TRUE.equals(config.getForceUpdate()));
                hot.setManifestUrl(config.getManifestUrl());
                hot.setSize(config.getFileSize());
                hot.setTitle(config.getTitle());
                hot.setContent(config.getContent());
                response.setHot(hot);
            }
        }
        return response;
    }

    private void validateConfig(VersionConfig entity, boolean isCreate) {
        if (StringUtils.isAnyBlank(entity.getMerchantNo(), entity.getPlatform(), entity.getChannel(),
                entity.getConfigType(), entity.getVersion())) {
            throw new ServiceException("必填字段缺失");
        }
        if (merchantMapper.selectByMerchantNo(entity.getMerchantNo()) == null) {
            throw new ServiceException("商户号不存在，请先配置商户接口");
        }
        if (VersionConstants.CONFIG_TYPE_PACKAGE.equals(entity.getConfigType())) {
            if (StringUtils.isEmpty(entity.getMinVersion()) || StringUtils.isEmpty(entity.getDownloadUrl())) {
                throw new ServiceException("整包更新需填写最低版本与下载地址");
            }
        } else if (VersionConstants.CONFIG_TYPE_HOT.equals(entity.getConfigType())) {
            if (StringUtils.isEmpty(entity.getManifestUrl())) {
                throw new ServiceException("热更新需填写 manifestUrl");
            }
        } else {
            throw new ServiceException("配置类型无效");
        }
        if (entity.getForceUpdate() == null) {
            entity.setForceUpdate(false);
        }
        if (entity.getRedirectToStore() == null) {
            entity.setRedirectToStore(false);
        }
    }

    private void validatePublishRequired(VersionConfig config) {
        if (VersionConstants.CONFIG_TYPE_HOT.equals(config.getConfigType())
                && StringUtils.isEmpty(config.getManifestUrl())) {
            throw new ServiceException("热更新 manifestUrl 不能为空");
        }
        if (VersionConstants.CONFIG_TYPE_PACKAGE.equals(config.getConfigType())
                && (StringUtils.isEmpty(config.getDownloadUrl()) || StringUtils.isEmpty(config.getMinVersion()))) {
            throw new ServiceException("整包发布缺少必填字段");
        }
    }

    private void evictCache(VersionConfig config) {
        cacheService.evictClientVersion(config.getMerchantNo(), config.getPlatform(), config.getChannel());
    }
}
