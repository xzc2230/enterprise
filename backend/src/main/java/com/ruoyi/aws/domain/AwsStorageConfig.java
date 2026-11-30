package com.ruoyi.aws.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.domain.AwsValues.Provider;
import java.time.Instant;

public class AwsStorageConfig extends AuditedRow {
    private Long id;
    private String name;
    private Instant firstBoundAt;
    private Long configVersion;
    private String verifiedAccountId;
    private Provider provider;
    private String region;
    private String bucket;
    private String endpoint;
    @JsonIgnore
    private String accessKeyCiphertext;
    @JsonIgnore
    private String secretKeyCiphertext;
    private String kmsKeyId;
    private Boolean pathStyleAccess;
    private EnabledStatus status;
    private Instant lastTestTime;
    private String lastTestResult;
    private String probeCleanup;
    private String probeProgress;
    private String destinationFingerprint;

    @JsonIgnore public String getProbeCleanup() { return probeCleanup; }
    public void setProbeCleanup(String value) { probeCleanup = value; }
    @JsonIgnore public String getProbeProgress() { return probeProgress; }
    public void setProbeProgress(String value) { probeProgress = value; }
    @JsonIgnore public String getDestinationFingerprint() { return destinationFingerprint; }
    public void setDestinationFingerprint(String value) { destinationFingerprint = value; }
    private boolean bound;
    private boolean migrating;
    private boolean fileReferenced;
    private boolean cleanupReferenced;
    @JsonIgnore public boolean isCleanupReferenced() { return cleanupReferenced; }
    public void setCleanupReferenced(boolean value) { cleanupReferenced=value; }

    @JsonIgnore public boolean isBound() { return bound; }
    public void setBound(boolean bound) { this.bound = bound; }
    @JsonIgnore public boolean isMigrating() { return migrating; }
    public void setMigrating(boolean migrating) { this.migrating = migrating; }
    @JsonIgnore public boolean isFileReferenced() { return fileReferenced; }
    public void setFileReferenced(boolean fileReferenced) { this.fileReferenced = fileReferenced; }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Instant getFirstBoundAt() {
        return firstBoundAt;
    }

    public void setFirstBoundAt(Instant firstBoundAt) {
        this.firstBoundAt = firstBoundAt;
    }

    public Long getConfigVersion() {
        return configVersion;
    }

    public void setConfigVersion(Long configVersion) {
        this.configVersion = configVersion;
    }

    public String getVerifiedAccountId() {
        return verifiedAccountId;
    }

    public void setVerifiedAccountId(String verifiedAccountId) {
        this.verifiedAccountId = verifiedAccountId;
    }

    public Provider getProvider() {
        return provider;
    }

    public void setProvider(Provider provider) {
        this.provider = provider;
    }

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public String getBucket() {
        return bucket;
    }

    public void setBucket(String bucket) {
        this.bucket = bucket;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public String getAccessKeyCiphertext() {
        return accessKeyCiphertext;
    }

    public void setAccessKeyCiphertext(String accessKeyCiphertext) {
        this.accessKeyCiphertext = accessKeyCiphertext;
    }

    public String getSecretKeyCiphertext() {
        return secretKeyCiphertext;
    }

    public void setSecretKeyCiphertext(String secretKeyCiphertext) {
        this.secretKeyCiphertext = secretKeyCiphertext;
    }

    public String getKmsKeyId() {
        return kmsKeyId;
    }

    public void setKmsKeyId(String kmsKeyId) {
        this.kmsKeyId = kmsKeyId;
    }

    public Boolean getPathStyleAccess() {
        return pathStyleAccess;
    }

    public void setPathStyleAccess(Boolean pathStyleAccess) {
        this.pathStyleAccess = pathStyleAccess;
    }

    public EnabledStatus getStatus() {
        return status;
    }

    public void setStatus(EnabledStatus status) {
        this.status = status;
    }

    public Instant getLastTestTime() {
        return lastTestTime;
    }

    public void setLastTestTime(Instant lastTestTime) {
        this.lastTestTime = lastTestTime;
    }

    public String getLastTestResult() {
        return lastTestResult;
    }

    public void setLastTestResult(String lastTestResult) {
        this.lastTestResult = lastTestResult;
    }
}
