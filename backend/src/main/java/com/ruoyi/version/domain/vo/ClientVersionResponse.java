package com.ruoyi.version.domain.vo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * 客户端版本检查响应
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ClientVersionResponse {

    @JsonProperty("package")
    private PackageVersion packageInfo;
    private HotVersion hot;

    @JsonProperty("package")
    public PackageVersion getPackageInfo() {
        return packageInfo;
    }

    public void setPackageInfo(PackageVersion packageInfo) {
        this.packageInfo = packageInfo;
    }

    public HotVersion getHot() {
        return hot;
    }

    public void setHot(HotVersion hot) {
        this.hot = hot;
    }

    public static class PackageVersion {
        private String version;
        private String minVersion;
        private Boolean force;
        private String url;
        private String md5;
        private Long size;
        private String title;
        private String content;
        private Boolean redirectToStore;

        public String getVersion() {
            return version;
        }

        public void setVersion(String version) {
            this.version = version;
        }

        public String getMinVersion() {
            return minVersion;
        }

        public void setMinVersion(String minVersion) {
            this.minVersion = minVersion;
        }

        public Boolean getForce() {
            return force;
        }

        public void setForce(Boolean force) {
            this.force = force;
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getMd5() {
            return md5;
        }

        public void setMd5(String md5) {
            this.md5 = md5;
        }

        public Long getSize() {
            return size;
        }

        public void setSize(Long size) {
            this.size = size;
        }

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }

        public String getContent() {
            return content;
        }

        public void setContent(String content) {
            this.content = content;
        }

        public Boolean getRedirectToStore() {
            return redirectToStore;
        }

        public void setRedirectToStore(Boolean redirectToStore) {
            this.redirectToStore = redirectToStore;
        }
    }

    public static class HotVersion {
        private String version;
        private Boolean force;
        private String manifestUrl;
        private Long size;
        private String title;
        private String content;

        public String getVersion() {
            return version;
        }

        public void setVersion(String version) {
            this.version = version;
        }

        public Boolean getForce() {
            return force;
        }

        public void setForce(Boolean force) {
            this.force = force;
        }

        public String getManifestUrl() {
            return manifestUrl;
        }

        public void setManifestUrl(String manifestUrl) {
            this.manifestUrl = manifestUrl;
        }

        public Long getSize() {
            return size;
        }

        public void setSize(Long size) {
            this.size = size;
        }

        public String getTitle() {
            return title;
        }

        public void setTitle(String title) {
            this.title = title;
        }

        public String getContent() {
            return content;
        }

        public void setContent(String content) {
            this.content = content;
        }
    }
}
