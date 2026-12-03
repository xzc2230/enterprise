package com.ruoyi.aws.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;

/** Safe, optional projection of an upload receipt; never contains request/provider payloads. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record UploadProgress(String phase, String method, Instant startedAt, Instant verificationStartedAt,
                             Instant updatedAt, long elapsedSeconds, String errorCode, String jobId, boolean slow,
                             Long verifiedBytes, Long totalBytes) {
    public UploadProgress(String phase, String method, Instant startedAt, Instant verificationStartedAt,
                          Instant updatedAt, long elapsedSeconds, String errorCode, String jobId, boolean slow) {
        this(phase, method, startedAt, verificationStartedAt, updatedAt, elapsedSeconds, errorCode, jobId, slow, null, null);
    }
}
