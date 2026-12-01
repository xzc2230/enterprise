package com.ruoyi.aws.service;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.StringUtils;
import com.ruoyi.version.constant.VersionConstants;
import com.ruoyi.version.domain.VersionConfig;
import com.ruoyi.version.domain.VersionMerchant;
import com.ruoyi.version.domain.vo.ClientVersionResponse;
import com.ruoyi.version.mapper.VersionConfigMapper;
import com.ruoyi.version.mapper.VersionMerchantMapper;
import com.ruoyi.version.service.VersionCacheService;
import org.springframework.stereotype.Service;
import java.util.List;

@Service
public class VersionReleaseCompatibilityService {
    private final VersionConfigMapper configMapper;
    private final VersionMerchantMapper merchantMapper;
    private final VersionCacheService cacheService;

    public VersionReleaseCompatibilityService(VersionConfigMapper configMapper,VersionMerchantMapper merchantMapper,
                                              VersionCacheService cacheService) {
        this.configMapper=configMapper;
        this.merchantMapper=merchantMapper;
        this.cacheService=cacheService;
    }

    public ClientVersionResponse getClientVersion(String merchantNo, String platform, String channel) {
        if (StringUtils.isAnyBlank(merchantNo, platform, channel)) {
            throw new ServiceException("参数不完整");
        }

        return cacheService.getOrLoad(
                merchantNo,
                platform,
                channel,
                () -> configMapper.clientSource(merchantNo),
                source -> buildClientResponse(configMapper.selectClientReleases(merchantNo,source,platform,channel)),
                () -> {
                    VersionMerchant merchant = merchantMapper.selectByMerchantNo(merchantNo);
                    return merchant == null
                            || !Integer.valueOf(VersionConstants.MERCHANT_ENABLED).equals(merchant.getStatus());
                });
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

}
