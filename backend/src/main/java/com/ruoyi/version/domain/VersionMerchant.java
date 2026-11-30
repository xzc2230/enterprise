package com.ruoyi.version.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.ruoyi.common.core.domain.BaseEntity;
import org.apache.commons.lang3.StringUtils;

import java.util.Date;

/**
 * 商户版本服务配置 tb_version_merchant
 */
public class VersionMerchant extends BaseEntity {

    private static final long serialVersionUID = 1L;

    private Long id;
    private String merchantNo;
    private String versionApiPath;
    private String apiBaseUrl;
    /** 0停用 1启用 */
    private Integer status;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getMerchantNo() {
        return merchantNo;
    }

    public void setMerchantNo(String merchantNo) {
        this.merchantNo = merchantNo;
    }

    public String getVersionApiPath() {
        return versionApiPath;
    }

    public void setVersionApiPath(String versionApiPath) {
        this.versionApiPath = versionApiPath;
    }

    public String getApiBaseUrl() {
        return apiBaseUrl;
    }

    public void setApiBaseUrl(String apiBaseUrl) {
        this.apiBaseUrl = apiBaseUrl;
    }

    public Integer getStatus() {
        return status;
    }

    public void setStatus(Integer status) {
        this.status = status;
    }

    /** 完整版本检查 URL，供管理端展示 */
    public String getFullApiUrl() {
        if (StringUtils.isBlank(apiBaseUrl)) {
            return versionApiPath;
        }
        String base = apiBaseUrl.endsWith("/") ? apiBaseUrl.substring(0, apiBaseUrl.length() - 1) : apiBaseUrl;
        String path = versionApiPath.startsWith("/") ? versionApiPath : "/" + versionApiPath;
        return base + path;
    }

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    @Override
    public Date getCreateTime() {
        return super.getCreateTime();
    }

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    @Override
    public Date getUpdateTime() {
        return super.getUpdateTime();
    }
}
