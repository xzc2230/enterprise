package com.ruoyi.aws.service;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.StringUtils;
import com.ruoyi.version.constant.VersionConstants;
import com.ruoyi.version.domain.VersionConfig;
import com.ruoyi.version.domain.vo.VersionReadSource;
import com.ruoyi.version.domain.vo.ClientVersionResponse;
import com.ruoyi.version.domain.vo.VersionCacheEntry;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.version.mapper.VersionConfigMapper;
import com.ruoyi.version.service.VersionCacheService;
import org.springframework.stereotype.Service;
import java.util.List;

@Service
public class VersionReleaseCompatibilityService {
    private final VersionConfigMapper configMapper;
    private final VersionCacheService cacheService;
    private final AwsDownloadTokenService tokens;
    private final ObjectMapper json;

    public VersionReleaseCompatibilityService(VersionConfigMapper configMapper,
                                              VersionCacheService cacheService,AwsDownloadTokenService tokens,ObjectMapper json) {
        this.configMapper=configMapper;
        this.cacheService=cacheService;
        this.tokens=tokens;
        this.json=json;
    }

    public ClientVersionResponse getClientVersion(String merchantNo, String platform, String channel) {
        if (StringUtils.isAnyBlank(merchantNo, platform, channel)) {
            throw new ServiceException("参数不完整");
        }

        var entry=cacheService.getEntry(
                merchantNo,
                platform,
                channel,
                () -> java.util.Objects.requireNonNullElse(configMapper.clientState(merchantNo,platform,channel),VersionReadSource.missing()),
                source -> buildEntry(source,configMapper.selectClientReleases(merchantNo,source.projectId(),platform,channel)));
        if (entry.getPackageFile()==null && entry.getManifestFile()==null) return entry.getData();
        // A request owns this copy. Neither a cache hit nor a miss can persist a bearer URL.
        var response=json.convertValue(entry.getData(),ClientVersionResponse.class);
        if (entry.getPackageFile()!=null) response.getPackageInfo().setUrl(link(entry,entry.getPackageFile()));
        if (entry.getManifestFile()!=null) response.getHot().setManifestUrl(link(entry,entry.getManifestFile()));
        return response;
    }

    private String link(VersionCacheEntry entry,VersionCacheEntry.ReleaseFile file) {
        return tokens.link(entry.getSourceProject(),file.fileId(),file.releaseId());
    }

    private VersionCacheEntry buildEntry(VersionReadSource source,List<VersionConfig> published) {
        ClientVersionResponse response = new ClientVersionResponse();
        var entry=VersionCacheEntry.ofData(response,source);
        for (VersionConfig config : published) {
            var file=config.getReleaseFileId()==null?null:new VersionCacheEntry.ReleaseFile(config.getId(),config.getReleaseFileId());
            if (VersionConstants.CONFIG_TYPE_PACKAGE.equals(config.getConfigType())) {
                ClientVersionResponse.PackageVersion pkg = new ClientVersionResponse.PackageVersion();
                pkg.setVersion(config.getVersion());
                pkg.setMinVersion(config.getMinVersion());
                pkg.setForce(Boolean.TRUE.equals(config.getForceUpdate()));
                entry.setPackageFile(file);
                pkg.setUrl(source.projectId()==0?config.getDownloadUrl():null);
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
                entry.setManifestFile(file);
                hot.setManifestUrl(source.projectId()==0?config.getManifestUrl():null);
                hot.setSize(config.getFileSize());
                hot.setTitle(config.getTitle());
                hot.setContent(config.getContent());
                response.setHot(hot);
            }
        }
        return entry;
    }

}
