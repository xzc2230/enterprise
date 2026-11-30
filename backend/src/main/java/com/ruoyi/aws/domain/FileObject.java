package com.ruoyi.aws.domain;

import com.ruoyi.aws.domain.AwsValues.FailureKind;
import com.ruoyi.aws.domain.AwsValues.FileOrigin;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import java.time.Instant;

public class FileObject extends AuditedRow {
    private Long id;
    private Long projectId;
    private Long folderId;
    private Long storageConfigId;
    private String displayName;
    private String objectKey;
    private FileOrigin origin;
    private String externalUrl;
    private String contentType;
    private String extension;
    private Long sizeBytes;
    private String etag;
    private String objectVersionId;
    private String publishedObjectKey;
    private String physicalObjectKey;
    private String physicalEtag;
    private String physicalVersion;
    private boolean cleanupViaMigrationReceipts;

    public boolean isCleanupViaMigrationReceipts() { return cleanupViaMigrationReceipts; }
    public void setCleanupViaMigrationReceipts(boolean value) { cleanupViaMigrationReceipts=value; }

    public String getPhysicalObjectKey() { return physicalObjectKey; }
    public void setPhysicalObjectKey(String value) { physicalObjectKey=value; }
    public String getPhysicalEtag() { return physicalEtag; }
    public void setPhysicalEtag(String value) { physicalEtag=value; }
    public String getPhysicalVersion() { return physicalVersion; }
    public void setPhysicalVersion(String value) { physicalVersion=value; }

    public String getPublishedObjectKey() { return publishedObjectKey; }
    public void setPublishedObjectKey(String value) { publishedObjectKey=value; }
    public String readKey() { return publishedObjectKey==null ? objectKey : publishedObjectKey; }

    public String getObjectVersionId() { return objectVersionId; }
    public void setObjectVersionId(String value) { objectVersionId=value; }
    private String md5;
    private String sha256;
    private FileStatus status;
    private FailureKind failureKind;
    private Instant recycledAt;
    private Instant purgeAfter;
    private Long recycleBatchId;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getProjectId() {
        return projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public Long getFolderId() {
        return folderId;
    }

    public void setFolderId(Long folderId) {
        this.folderId = folderId;
    }

    public Long getStorageConfigId() {
        return storageConfigId;
    }

    public void setStorageConfigId(Long storageConfigId) {
        this.storageConfigId = storageConfigId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getObjectKey() {
        return objectKey;
    }

    public void setObjectKey(String objectKey) {
        this.objectKey = objectKey;
    }

    public FileOrigin getOrigin() {
        return origin;
    }

    public void setOrigin(FileOrigin origin) {
        this.origin = origin;
    }

    public String getExternalUrl() {
        return externalUrl;
    }

    public void setExternalUrl(String externalUrl) {
        this.externalUrl = externalUrl;
    }

    public String getContentType() {
        return contentType;
    }

    public void setContentType(String contentType) {
        this.contentType = contentType;
    }

    public String getExtension() {
        return extension;
    }

    public void setExtension(String extension) {
        this.extension = extension;
    }

    public Long getSizeBytes() {
        return sizeBytes;
    }

    public void setSizeBytes(Long sizeBytes) {
        this.sizeBytes = sizeBytes;
    }

    public String getEtag() {
        return etag;
    }

    public void setEtag(String etag) {
        this.etag = etag;
    }

    public String getMd5() {
        return md5;
    }

    public void setMd5(String md5) {
        this.md5 = md5;
    }

    public String getSha256() {
        return sha256;
    }

    public void setSha256(String sha256) {
        this.sha256 = sha256;
    }

    public FileStatus getStatus() {
        return status;
    }

    public void setStatus(FileStatus status) {
        this.status = status;
    }

    public FailureKind getFailureKind() {
        return failureKind;
    }

    public void setFailureKind(FailureKind failureKind) {
        this.failureKind = failureKind;
    }

    public Instant getRecycledAt() {
        return recycledAt;
    }

    public void setRecycledAt(Instant recycledAt) {
        this.recycledAt = recycledAt;
    }

    public Instant getPurgeAfter() {
        return purgeAfter;
    }

    public void setPurgeAfter(Instant purgeAfter) {
        this.purgeAfter = purgeAfter;
    }

    public Long getRecycleBatchId() {
        return recycleBatchId;
    }

    public void setRecycleBatchId(Long recycleBatchId) {
        this.recycleBatchId = recycleBatchId;
    }
}
