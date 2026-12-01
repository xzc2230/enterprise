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

    static String recoverOrdinaryNullSlot(S3Client s3,AwsStorageConfig row,ProbeJournalStore.Entry entry,String version,String account,StorageProbeVerifier.Deadline time) {
        // CopyObject preserves metadata and checksum. A listed immutable version cannot replace a missing PUT receipt.
        if (!"null".equals(version)) return null;
        try {
            var state=s3.getBucketVersioning(GetBucketVersioningRequest.builder().bucket(row.getBucket())
                    .expectedBucketOwner(account).overrideConfiguration(time.call()).build());
            if (state==null || state.statusAsString()!=null) return null;
            var policy=s3.getBucketPolicy(GetBucketPolicyRequest.builder().bucket(row.getBucket())
                    .expectedBucketOwner(account).overrideConfiguration(time.call()).build());
            if (policy==null || !com.ruoyi.aws.storage.ReservedPrefixPolicy.protects(policy.policy(),row,entry.key,account)) return null;
        } catch (S3Exception unavailablePolicy) {
            if (unavailablePolicy.statusCode()==403 || unavailablePolicy.statusCode()==404) return null;
            throw unavailablePolicy;
        }
        try { return inspectVersion(s3,row,entry,version,null,account,time); }
        catch (S3Exception missing) { if (missing.statusCode()==404) return null; throw missing; }
    }

    static void checkVersion(S3Client s3,AwsStorageConfig row,ProbeJournalStore.Entry entry,String version,String etag,String account,StorageProbeVerifier.Deadline time) {
        if (etag==null || !etag.equals(inspectVersion(s3,row,entry,version,etag,account,time))) throw StorageFailure.conflict();
    }

    private static String inspectVersion(S3Client s3,AwsStorageConfig row,ProbeJournalStore.Entry entry,String version,String etag,String account,StorageProbeVerifier.Deadline time) {
        var observed=s3.headObject(HeadObjectRequest.builder().bucket(row.getBucket()).key(entry.key).versionId(version)
                .ifMatch(etag).expectedBucketOwner(account).checksumMode(ChecksumMode.ENABLED).overrideConfiguration(time.call()).build());
        String actualVersion=observed==null || observed.versionId()==null ? "null" : observed.versionId();
        if (observed==null || !version.equals(actualVersion) || !entry.nonce.equals(observed.metadata().get("cleanup-probe"))
                || !Long.valueOf(1).equals(observed.contentLength()) || !SHA256.equals(observed.checksumSHA256())
                || observed.eTag()==null || observed.eTag().isBlank()) return null;
        return observed.eTag();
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
