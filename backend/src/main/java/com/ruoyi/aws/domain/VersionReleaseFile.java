package com.ruoyi.aws.domain;

import com.ruoyi.aws.domain.AwsValues.FileRole;
import java.time.Instant;

public class VersionReleaseFile extends AuditedRow {
    private Long releaseId;
    private Long fileId;
    private FileRole fileRole;
    private Long projectId;
    private Integer sortOrder;
    private Boolean requiredFlag;
    private Boolean active;
    private Instant unlinkedAt;
    private String unlinkedBy;

    public Boolean getActive() {
        return active;
    }

    public void setActive(Boolean active) {
        this.active = active;
    }

    public Instant getUnlinkedAt() {
        return unlinkedAt;
    }

    public void setUnlinkedAt(Instant unlinkedAt) {
        this.unlinkedAt = unlinkedAt;
    }

    public String getUnlinkedBy() {
        return unlinkedBy;
    }

    public void setUnlinkedBy(String unlinkedBy) {
        this.unlinkedBy = unlinkedBy;
    }

    public Long getReleaseId() {
        return releaseId;
    }

    public void setReleaseId(Long releaseId) {
        this.releaseId = releaseId;
    }

    public Long getFileId() {
        return fileId;
    }

    public void setFileId(Long fileId) {
        this.fileId = fileId;
    }

    public FileRole getFileRole() {
        return fileRole;
    }

    public void setFileRole(FileRole fileRole) {
        this.fileRole = fileRole;
    }

    public Long getProjectId() {
        return projectId;
    }

    public void setProjectId(Long projectId) {
        this.projectId = projectId;
    }

    public Integer getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
    }

    public Boolean getRequiredFlag() {
        return requiredFlag;
    }

    public void setRequiredFlag(Boolean requiredFlag) {
        this.requiredFlag = requiredFlag;
    }
}
