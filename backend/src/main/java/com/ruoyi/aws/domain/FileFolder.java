package com.ruoyi.aws.domain;

import com.ruoyi.aws.domain.AwsValues.FolderStatus;
import java.time.Instant;

public class FileFolder extends AuditedRow {
    private Long id;
    private Long projectId;
    private Long parentId;
    private String folderName;
    private String pathCache;
    private Integer depth;
    private FolderStatus status;
    private Instant recycledAt;
    private Instant purgeAfter;
    private Long recycleBatchId;
    private String s3MarkerKey;
    private Long s3MarkerConfigId;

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

    public Long getParentId() {
        return parentId;
    }

    public void setParentId(Long parentId) {
        this.parentId = parentId;
    }

    public String getFolderName() {
        return folderName;
    }

    public void setFolderName(String folderName) {
        this.folderName = folderName;
    }

    public String getPathCache() {
        return pathCache;
    }

    public void setPathCache(String pathCache) {
        this.pathCache = pathCache;
    }

    public Integer getDepth() {
        return depth;
    }

    public void setDepth(Integer depth) {
        this.depth = depth;
    }

    public FolderStatus getStatus() {
        return status;
    }

    public void setStatus(FolderStatus status) {
        this.status = status;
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

    public String getS3MarkerKey() { return s3MarkerKey; }
    public void setS3MarkerKey(String s3MarkerKey) { this.s3MarkerKey = s3MarkerKey; }
    public Long getS3MarkerConfigId() { return s3MarkerConfigId; }
    public void setS3MarkerConfigId(Long s3MarkerConfigId) { this.s3MarkerConfigId = s3MarkerConfigId; }
}
