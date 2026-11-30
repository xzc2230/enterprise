package com.ruoyi.aws.domain;

/** Values persisted by the AWS file-center schema. */
public final class AwsValues {
    private AwsValues() {}

    public enum Provider { AWS_S3 }

    public enum EnabledStatus { ENABLED, DISABLED }

    public enum TaskStatus { PENDING, RUNNING, RETRY, SUCCEEDED, ALERT }

    public enum FolderStatus { ACTIVE, RECYCLED, DELETED }

    public enum FileOrigin { S3, EXTERNAL }

    public enum FileStatus { UPLOADING, AVAILABLE, RECYCLED, DELETING, DELETED, FAILED }

    public enum FailureKind { UPLOAD, RECONCILIATION }

    public enum ReleaseStatus { DRAFT, PUBLISHED, OFFLINE }

    public enum FileRole { PACKAGE, MANIFEST, RESOURCE, ATTACHMENT }

    public enum DownloadStatus { REDIRECTED }

    public enum BillingItem { STORAGE_GB_DAY, UPLOAD_REQUEST, DOWNLOAD_REQUEST, DOWNLOAD_GB }

    public enum PeriodType { DAY, MONTH }

    public enum BillStatus { OPEN, CALCULATED, FROZEN }

    public enum EntryKind { BASE, ADJUSTMENT }
}
