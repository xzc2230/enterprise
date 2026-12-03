package com.ruoyi.aws.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import java.time.Instant;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record FileView(long id, long projectId, long folderId, String displayName,
                       @JsonInclude(JsonInclude.Include.ALWAYS) String contentType, String extension,
                       @JsonInclude(JsonInclude.Include.ALWAYS) Long sizeBytes, String etag, String objectVersionId, String md5, String sha256, FileStatus status,
                       Instant recycledAt, Instant purgeAfter, com.ruoyi.aws.domain.AwsValues.FailureKind failureKind,
                       UploadProgress uploadProgress) {
    public FileView(long id, long projectId, long folderId, String displayName, String contentType, String extension,
                    Long sizeBytes, String etag, String objectVersionId, String md5, String sha256, FileStatus status,
                    Instant recycledAt, Instant purgeAfter, com.ruoyi.aws.domain.AwsValues.FailureKind failureKind) {
        this(id, projectId, folderId, displayName, contentType, extension, sizeBytes, etag, objectVersionId, md5, sha256,
                status, recycledAt, purgeAfter, failureKind, null);
    }

    public static FileView of(FileObject f) {
        return of(f, null);
    }

    public static FileView of(FileObject f, UploadProgress progress) {
        return new FileView(f.getId(), f.getProjectId(), f.getFolderId(), f.getDisplayName(), f.getContentType(),
                f.getExtension(), f.getSizeBytes(), f.getEtag(), f.getObjectVersionId(), f.getMd5(), f.getSha256(), f.getStatus(),
                f.getRecycledAt(), f.getPurgeAfter(),f.getFailureKind(),progress);
    }
}
