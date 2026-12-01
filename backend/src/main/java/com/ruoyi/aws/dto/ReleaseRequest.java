package com.ruoyi.aws.dto;

import com.ruoyi.aws.domain.AwsValues.FileRole;
import com.ruoyi.aws.domain.VersionRelease;
import com.ruoyi.aws.domain.VersionReleaseFile;
import java.util.List;

public record ReleaseRequest(@MetadataId Long projectId, String platform, String channel, String releaseType,
        String version, String minVersion, Boolean forceUpdate, Boolean redirectToStore, String title,
        String content, List<File> files) {

    public record File(@MetadataId Long fileId, FileRole fileRole, Integer sortOrder, Boolean requiredFlag) {
        public static File of(VersionReleaseFile f) {
            return new File(f.getFileId(),f.getFileRole(),f.getSortOrder(),f.getRequiredFlag());
        }
    }

    public static ReleaseRequest of(VersionRelease r,List<File> files) {
        return new ReleaseRequest(r.getProjectId(),r.getPlatform(),r.getChannel(),r.getReleaseType(),r.getVersion(),
                r.getMinVersion(),r.getForceUpdate(),r.getRedirectToStore(),r.getTitle(),r.getContent(),files);
    }

    public void apply(VersionRelease r) {
        r.setPlatform(platform);
        r.setChannel(channel);
        r.setReleaseType(releaseType);
        r.setVersion(version);
        r.setMinVersion(minVersion);
        r.setForceUpdate(Boolean.TRUE.equals(forceUpdate));
        r.setRedirectToStore(Boolean.TRUE.equals(redirectToStore));
        r.setTitle(title);
        r.setContent(content);
    }
}
