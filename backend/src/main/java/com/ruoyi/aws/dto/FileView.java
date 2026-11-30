package com.ruoyi.aws.dto;

import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import java.time.Instant;

public record FileView(long id, long projectId, long folderId, String displayName, String contentType, String extension,
                       Long sizeBytes, String etag, String md5, String sha256, FileStatus status,
                       Instant recycledAt, Instant purgeAfter) {
    public static FileView of(FileObject f) {
        return new FileView(f.getId(), f.getProjectId(), f.getFolderId(), f.getDisplayName(), f.getContentType(),
                f.getExtension(), f.getSizeBytes(), f.getEtag(), f.getMd5(), f.getSha256(), f.getStatus(),
                f.getRecycledAt(), f.getPurgeAfter());
    }
}
