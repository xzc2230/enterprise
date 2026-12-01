package com.ruoyi.version.domain.vo;

import com.ruoyi.version.domain.vo.ClientVersionResponse;

import java.io.Serializable;

/**
 * 版本检查缓存条目（含空值标记，防穿透）
 */
public class VersionCacheEntry implements Serializable {

    private static final long serialVersionUID = 1L;

    private boolean nullValue;
    private ClientVersionResponse data;
    private Long sourceProject;
    private Long merchantId;
    private Long generation;
    public record ReleaseFile(long releaseId,long fileId) {}
    private ReleaseFile packageFile;
    private ReleaseFile manifestFile;
    public ReleaseFile getPackageFile() { return packageFile; }
    public void setPackageFile(ReleaseFile file) { packageFile=file; }
    public ReleaseFile getManifestFile() { return manifestFile; }
    public void setManifestFile(ReleaseFile file) { manifestFile=file; }

    public static VersionCacheEntry ofData(ClientVersionResponse data,long sourceProject) {
        return ofData(data,new VersionReadSource(sourceProject,0,0,"",true));
    }

    public static VersionCacheEntry ofData(ClientVersionResponse data,VersionReadSource source) {
        VersionCacheEntry entry = new VersionCacheEntry();
        entry.nullValue = !source.enabled();
        entry.data = data;
        entry.sourceProject = source.projectId();
        entry.merchantId = source.merchantId();
        entry.generation = source.generation();
        return entry;
    }

    public static VersionCacheEntry nullMarker() {
        VersionCacheEntry entry = new VersionCacheEntry();
        entry.nullValue = true;
        return entry;
    }

    public boolean isNullValue() {
        return nullValue;
    }

    public ClientVersionResponse getData() {
        return data;
    }

    public Long getSourceProject() { return sourceProject; }
    public Long getMerchantId() { return merchantId; }
    public Long getGeneration() { return generation; }

    public boolean matches(VersionReadSource source) {
        return Long.valueOf(source.projectId()).equals(sourceProject) && Long.valueOf(source.merchantId()).equals(merchantId)
                && Long.valueOf(source.generation()).equals(generation) && nullValue==!source.enabled();
    }
}
