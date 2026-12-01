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

    public static VersionCacheEntry ofData(ClientVersionResponse data,long sourceProject) {
        VersionCacheEntry entry = new VersionCacheEntry();
        entry.nullValue = false;
        entry.data = data;
        entry.sourceProject = sourceProject;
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
}
