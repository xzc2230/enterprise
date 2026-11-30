package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsStorageConfig;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

final class StorageProbeCalls {
    private static final String SHA256 = "S/USLzRFVMU73i67jNK349FgCtYxw4Wl18ziPHeFRZo=";

    private StorageProbeCalls() {}

    static void headBucket(S3Client s3, AwsStorageConfig row, StorageProbeVerifier.Deadline deadline) {
        s3.headBucket(HeadBucketRequest.builder().bucket(row.getBucket())
                .overrideConfiguration(deadline.call()).build());
    }

    static PutObjectResponse put(S3Client s3, AwsStorageConfig row, String key, StorageProbeVerifier.Deadline deadline) {
        var request = PutObjectRequest.builder().bucket(row.getBucket()).key(key).checksumSHA256(SHA256)
                .overrideConfiguration(deadline.call());
        if (row.getKmsKeyId() != null) {
            request.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(row.getKmsKeyId());
        }
        return s3.putObject(request.build(), RequestBody.fromBytes(new byte[]{1}));
    }

    static PutObjectResponse putCleanupProbe(S3Client s3,AwsStorageConfig row,String key,String nonce,String account,StorageProbeVerifier.Deadline time) {
        var request=PutObjectRequest.builder().bucket(row.getBucket()).key(key).ifNoneMatch("*").checksumSHA256(SHA256)
                .metadata(java.util.Map.of("cleanup-probe",nonce)).expectedBucketOwner(account).overrideConfiguration(time.call());
        if (row.getKmsKeyId()!=null) request.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(row.getKmsKeyId());
        return s3.putObject(request.build(),RequestBody.fromBytes(new byte[]{1}));
    }

    static void checkVersion(S3Client s3,AwsStorageConfig row,ProbeJournalStore.Entry entry,String account,StorageProbeVerifier.Deadline time) {
        var observed=s3.headObject(HeadObjectRequest.builder().bucket(row.getBucket()).key(entry.key).versionId(entry.acknowledgedVersion)
                .ifMatch(entry.acknowledgedEtag).expectedBucketOwner(account).checksumMode(ChecksumMode.ENABLED).overrideConfiguration(time.call()).build());
        String version=observed==null || observed.versionId()==null ? "null" : observed.versionId();
        if (observed==null || !version.equals(entry.acknowledgedVersion) || !entry.nonce.equals(observed.metadata().get("cleanup-probe"))
                || !Long.valueOf(1).equals(observed.contentLength()) || !SHA256.equals(observed.checksumSHA256())
                || entry.acknowledgedEtag==null || !entry.acknowledgedEtag.equals(observed.eTag())) throw StorageFailure.conflict();
    }

    static void checkCurrent(S3Client s3, AwsStorageConfig row, String key, PutObjectResponse written,
                             StorageProbeVerifier.Deadline deadline) {
        var current = s3.headObject(HeadObjectRequest.builder().bucket(row.getBucket()).key(key)
                .checksumMode(ChecksumMode.ENABLED).overrideConfiguration(deadline.call()).build());
        if (!Long.valueOf(1).equals(current.contentLength()) || !SHA256.equals(current.checksumSHA256())
                || (written.versionId() != null && !written.versionId().equals(current.versionId()))
                || (written.eTag() != null && !written.eTag().equals(current.eTag()))) {
            throw new IllegalStateException("Current probe object does not match the acknowledged write");
        }
    }
}
