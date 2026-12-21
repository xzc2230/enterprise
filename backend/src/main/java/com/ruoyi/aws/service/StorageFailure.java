package com.ruoyi.aws.service;

import org.springframework.http.HttpStatus;

public final class StorageFailure extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final Detail detail;
    public record Detail(String reason, java.util.List<com.ruoyi.aws.dto.StorageDiagnosticStep> steps) {}

    private StorageFailure(HttpStatus status, String code, String message) {
        this(status,code,message,null);
    }
    private StorageFailure(HttpStatus status, String code, String message, Detail detail) {
        super(message);
        this.status = status;
        this.code = code;
        this.detail = detail;
    }

    public HttpStatus status() { return status; }
    public String code() { return code; }
    public Detail detail() { return detail; }

    static StorageFailure verification(StorageConnectionCheck.Outcome outcome) {
        String reason=switch(outcome.message()) {
            case "FORBIDDEN","INVALID_CREDENTIALS","ACCOUNT_MISMATCH","NOT_FOUND","CONFIGURATION_ERROR",
                 "CLEANUP_FORBIDDEN","CLEANUP_INVALID_CREDENTIALS","CLEANUP_CONFIGURATION_ERROR" -> "STORAGE_"+outcome.message();
            default -> "STORAGE_CONFIGURATION_ERROR";
        };
        return new StorageFailure(HttpStatus.CONFLICT,"CONFLICT","Storage capability verification failed",
                new Detail(reason,outcome.steps()));
    }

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

    static StorageFailure projectMerchantExists() {
        return new StorageFailure(HttpStatus.CONFLICT, "CONFLICT", "Merchant already has an AWS project",
                new Detail("PROJECT_MERCHANT_EXISTS",java.util.List.of()));
    }

    static StorageFailure missing() {
        return new StorageFailure(HttpStatus.NOT_FOUND, "NOT_FOUND", "Storage configuration not found");
    }

    static StorageFailure conflict() {
        return new StorageFailure(HttpStatus.CONFLICT, "CONFLICT", "Storage configuration change conflicts with its current state");
    }

    static StorageFailure deletionBusy() {
        return new StorageFailure(HttpStatus.CONFLICT, "CONFLICT", "Storage data is in use by a running operation",
                new Detail("STORAGE_DELETE_BUSY", java.util.List.of()));
    }

    static StorageFailure deletionSharedHistory() {
        return new StorageFailure(HttpStatus.CONFLICT, "CONFLICT", "Storage records are referenced outside the deletion scope",
                new Detail("STORAGE_DELETE_REFERENCED", java.util.List.of()));
    }

    static StorageFailure continuation() {
        return new StorageFailure(HttpStatus.CONFLICT, "CONFLICT",
                "Capability verification is in progress. Retry the same request after cleanup reconciliation.",
                new Detail("STORAGE_VERIFICATION_PENDING",java.util.List.of()));
    }

    public static StorageFailure invalidMetadata() {
        return new StorageFailure(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "Invalid file or folder request");
    }

    static StorageFailure invalidUpload(String reason, String message) {
        return new StorageFailure(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", message,
                new Detail(reason, java.util.List.of()));
    }

    public static StorageFailure metadataMissing() {
        return new StorageFailure(HttpStatus.NOT_FOUND, "NOT_FOUND", "File or folder not found");
    }

    public static StorageFailure metadataConflict() {
        return new StorageFailure(HttpStatus.CONFLICT, "CONFLICT", "File or folder operation conflicts with its current state");
    }

    static StorageFailure uploadNameExists() {
        return new StorageFailure(HttpStatus.CONFLICT,"CONFLICT","A file already uses this name",
                new Detail("UPLOAD_NAME_EXISTS",java.util.List.of()));
    }

    static StorageFailure folderPathConflict() {
        return new StorageFailure(HttpStatus.CONFLICT,"CONFLICT","This folder path is already in use",
                new Detail("FOLDER_PATH_EXISTS",java.util.List.of()));
    }

    static StorageFailure folderStorageForbidden() {
        return new StorageFailure(HttpStatus.FORBIDDEN,"FORBIDDEN","S3 denied creation of the folder marker",
                new Detail("FOLDER_STORAGE_FORBIDDEN",java.util.List.of()));
    }

    static StorageFailure storagePathTooLong() {
        return invalidUpload("STORAGE_PATH_TOO_LONG","The S3 key exceeds the supported length");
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
