package com.ruoyi.aws.dto;

import com.ruoyi.version.domain.VersionConfig;
import java.util.List;

/** Old field names and modern file bindings share one validated release request. */
public class LegacyVersionConfigRequest extends VersionConfig {
    private Long projectId;
    private String releaseType;
    private Long fileId;
    private List<ReleaseRequest.File> files;
    public Long getProjectId() { return projectId; }
    public void setProjectId(Long value) { projectId=value; }
    public String getReleaseType() { return releaseType; }
    public void setReleaseType(String value) { releaseType=value; }
    public Long getFileId() { return fileId; }
    public void setFileId(Long value) { fileId=value; }
    public List<ReleaseRequest.File> getFiles() { return files; }
    public void setFiles(List<ReleaseRequest.File> value) { files=value; }
}
