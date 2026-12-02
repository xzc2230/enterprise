package com.ruoyi.aws.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.domain.AwsValues.Provider;
import java.time.Instant;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record StorageConfigResponse(long id, String name, String region, String bucket, String endpoint,
        String kmsKeyId, boolean pathStyleAccess, EnabledStatus status, boolean credentialsConfigured,
        String accountId, Provider provider, boolean destinationLocked, boolean disableAllowed, boolean cleanupPending,
        Instant lastTestTime, String lastTestResult) {
    public static StorageConfigResponse from(AwsStorageConfig row) {
        boolean pending = row.getProbeCleanup() != null || "CLEANUP_PENDING".equals(row.getLastTestResult())
                || "CLEANUP_TOMBSTONE".equals(row.getLastTestResult());
        return new StorageConfigResponse(row.getId(), row.getName(), row.getRegion(), row.getBucket(), row.getEndpoint(),
                row.getKmsKeyId(), row.getPathStyleAccess(), row.getStatus(),
                row.getAccessKeyCiphertext() != null && row.getSecretKeyCiphertext() != null, row.getVerifiedAccountId(),
                row.getProvider(), pending || row.isBound() || row.isFileReferenced() || row.getFirstBoundAt() != null || row.isMigrating(),
                !pending && !row.isBound() && !row.isMigrating(), pending,
                row.getLastTestTime(), row.getLastTestResult());
    }
}
