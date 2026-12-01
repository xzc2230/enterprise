package com.ruoyi.aws.service;

import org.springframework.http.HttpStatus;

public final class StorageFailure extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    private StorageFailure(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() { return status; }
    public String code() { return code; }

    public static StorageFailure invalid() {
        return new StorageFailure(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "Invalid storage configuration");
    }

    public static StorageFailure invalidProject() {
        return new StorageFailure(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "Invalid project request");
    }

    public static StorageFailure missingBill() {
        return new StorageFailure(HttpStatus.NOT_FOUND, "NOT_FOUND", "Bill not found");
    }

    public static StorageFailure billingConflict() {
        return new StorageFailure(HttpStatus.CONFLICT, "CONFLICT", "Billing period, usage or price rules require review");
    }

    static StorageFailure missingProject() {
        return new StorageFailure(HttpStatus.NOT_FOUND, "NOT_FOUND", "Project or merchant not found");
    }

    static StorageFailure projectConflict() {
        return new StorageFailure(HttpStatus.CONFLICT, "CONFLICT", "Project change conflicts with its current state");
    }

    static StorageFailure missing() {
        return new StorageFailure(HttpStatus.NOT_FOUND, "NOT_FOUND", "Storage configuration not found");
    }

    static StorageFailure conflict() {
        return new StorageFailure(HttpStatus.CONFLICT, "CONFLICT", "Storage configuration change conflicts with its current state");
    }

    static StorageFailure continuation() {
        return new StorageFailure(HttpStatus.CONFLICT, "CONFLICT",
                "Capability verification is in progress. Retry the same request after cleanup reconciliation.");
    }

    public static StorageFailure invalidMetadata() {
        return new StorageFailure(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "Invalid file or folder request");
    }

    public static StorageFailure metadataMissing() {
        return new StorageFailure(HttpStatus.NOT_FOUND, "NOT_FOUND", "File or folder not found");
    }

    public static StorageFailure metadataConflict() {
        return new StorageFailure(HttpStatus.CONFLICT, "CONFLICT", "File or folder operation conflicts with its current state");
    }

    public static StorageFailure uploadFailed() {
        return new StorageFailure(HttpStatus.UNPROCESSABLE_ENTITY, "UPLOAD_FAILED", "Upload integrity verification failed");
    }

    public static StorageFailure invalidRelease() {
        return new StorageFailure(HttpStatus.BAD_REQUEST,"INVALID_ARGUMENT","Invalid release fields or file roles");
    }

    static StorageFailure missingRelease() {
        return new StorageFailure(HttpStatus.NOT_FOUND,"NOT_FOUND","Release not found");
    }

    static StorageFailure releaseConflict() {
        return new StorageFailure(HttpStatus.CONFLICT,"CONFLICT","Release or file state prevents this operation");
    }

    public static StorageFailure unavailable() {
        return new StorageFailure(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE", "Storage service unavailable");
    }

    public static StorageFailure invalidGrant() {
        return new StorageFailure(HttpStatus.UNAUTHORIZED,"UNAUTHENTICATED","Invalid or expired download token");
    }

    static StorageFailure downloadForbidden() {
        return new StorageFailure(HttpStatus.FORBIDDEN,"FORBIDDEN","Download is unavailable for this grant");
    }
}
