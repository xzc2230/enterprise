package com.ruoyi.aws.domain;

import com.ruoyi.aws.domain.AwsValues.EnabledStatus;

public class StorageProject extends AuditedRow {
    private Long id;
    private String merchantNo;
    private String projectCode;
    private String projectName;
    private Long storageConfigId;
    private Long bindingVersion;
    private String rootPrefix;
    private String currency;
    private EnabledStatus status;
    private Boolean legacyDefault;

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

    public String getProjectCode() {
        return projectCode;
    }

    public void setProjectCode(String projectCode) {
        this.projectCode = projectCode;
    }

    public String getProjectName() {
        return projectName;
    }

    public void setProjectName(String projectName) {
        this.projectName = projectName;
    }

    public Long getStorageConfigId() {
        return storageConfigId;
    }

    public void setStorageConfigId(Long storageConfigId) {
        this.storageConfigId = storageConfigId;
    }

    public Long getBindingVersion() {
        return bindingVersion;
    }

    public void setBindingVersion(Long bindingVersion) {
        this.bindingVersion = bindingVersion;
    }

    public String getRootPrefix() {
        return rootPrefix;
    }

    public void setRootPrefix(String rootPrefix) {
        this.rootPrefix = rootPrefix;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public EnabledStatus getStatus() {
        return status;
    }

    public void setStatus(EnabledStatus status) {
        this.status = status;
    }

    public Boolean getLegacyDefault() {
        return legacyDefault;
    }

    public void setLegacyDefault(Boolean legacyDefault) {
        this.legacyDefault = legacyDefault;
    }
}
