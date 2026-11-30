package com.ruoyi.aws.service;

import com.ruoyi.aws.storage.ReservedPrefixPolicy;
import java.util.ArrayList;
import java.util.List;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

/** Exercises cleanup using a fresh journal-owned key. An unacknowledged upload ID never authorizes an abort. */
final class CleanupProbeMultipart {
    private CleanupProbeMultipart() {}

    static void verify(S3Client s3,ProbeJournalStore.Lease lease,ProbeJournalStore.Entry entry,StorageProbeVerifier.Deadline time) {
        var row=lease.row;
        var mode=s3.getBucketVersioning(GetBucketVersioningRequest.builder().bucket(row.getBucket())
                .expectedBucketOwner(lease.data.account).overrideConfiguration(time.call()).build());
        if (mode==null || mode.status()==BucketVersioningStatus.UNKNOWN_TO_SDK_VERSION) throw StorageFailure.conflict();
        if (mode.status()==null && (entry.key.contains("/objects/") || entry.key.contains("/.file-center/published/"))) {
            var policy=s3.getBucketPolicy(GetBucketPolicyRequest.builder().bucket(row.getBucket()).expectedBucketOwner(lease.data.account)
                    .overrideConfiguration(time.call()).build());
            if (policy==null || !ReservedPrefixPolicy.protects(policy.policy(),row,entry.key,lease.data.account)) throw StorageFailure.conflict();
        }
        if (!inventory(s3,lease,entry,time).isEmpty()) throw StorageFailure.conflict();
        entry.multipartIntent=true;
        lease.save(true);
        var create=CreateMultipartUploadRequest.builder().bucket(row.getBucket()).key(entry.key)
                .expectedBucketOwner(lease.data.account).overrideConfiguration(time.call());
        if (row.getKmsKeyId()!=null) create.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(row.getKmsKeyId());
        var created=s3.createMultipartUpload(create.build());
        if (created==null || created.uploadId()==null || created.uploadId().isBlank()) throw StorageFailure.conflict();
        entry.probeUploadId=created.uploadId();
        lease.save(true);
        if (s3.listParts(parts(lease,entry,time))==null) throw StorageFailure.conflict();
        abort(s3,lease,entry,time,true);
        if (!inventory(s3,lease,entry,time).isEmpty()) throw StorageFailure.conflict();
        entry.multipartClosed=true;
        lease.save(true);
    }

    static boolean reconcile(S3Client s3,ProbeJournalStore.Lease lease,ProbeJournalStore.Entry entry,StorageProbeVerifier.Deadline time) {
        if (!entry.multipartIntent) return false;
        var active=inventory(s3,lease,entry,time);
        if (active.stream().anyMatch(id->!id.equals(entry.probeUploadId))) throw StorageFailure.conflict();
        if (entry.probeUploadId!=null && (!entry.multipartClosed || !active.isEmpty())) {
            abort(s3,lease,entry,time,false);
            if (!inventory(s3,lease,entry,time).isEmpty()) throw StorageFailure.conflict();
            entry.multipartClosed=true;
            lease.save(true);
        }
        return !active.isEmpty();
    }

    private static ListPartsRequest parts(ProbeJournalStore.Lease lease,ProbeJournalStore.Entry entry,StorageProbeVerifier.Deadline time) {
        return ListPartsRequest.builder().bucket(lease.row.getBucket()).key(entry.key).uploadId(entry.probeUploadId)
                .expectedBucketOwner(lease.data.account).overrideConfiguration(time.call()).build();
    }

    private static void abort(S3Client s3,ProbeJournalStore.Lease lease,ProbeJournalStore.Entry entry,StorageProbeVerifier.Deadline time,boolean requireAcknowledgment) {
        try {
            var result=s3.abortMultipartUpload(AbortMultipartUploadRequest.builder().bucket(lease.row.getBucket()).key(entry.key)
                    .uploadId(entry.probeUploadId).expectedBucketOwner(lease.data.account).overrideConfiguration(time.call()).build());
            if (result==null) throw StorageFailure.conflict();
        } catch (S3Exception failure) {
            if (requireAcknowledgment || !gone(failure)) throw failure;
        }
        try { s3.listParts(parts(lease,entry,time)); }
        catch (S3Exception failure) { if (gone(failure)) return; throw failure; }
        throw StorageFailure.conflict();
    }

    private static boolean gone(S3Exception failure) {
        return failure.statusCode()==404 && failure.awsErrorDetails()!=null && "NoSuchUpload".equals(failure.awsErrorDetails().errorCode());
    }

    private static List<String> inventory(S3Client s3,ProbeJournalStore.Lease lease,ProbeJournalStore.Entry entry,StorageProbeVerifier.Deadline time) {
        var uploads=new ArrayList<String>();
        String keyMarker=null,idMarker=null;
        do {
            var page=s3.listMultipartUploads(ListMultipartUploadsRequest.builder().bucket(lease.row.getBucket()).prefix(entry.key)
                    .keyMarker(keyMarker).uploadIdMarker(idMarker).expectedBucketOwner(lease.data.account).overrideConfiguration(time.call()).build());
            if (page==null) throw StorageFailure.conflict();
            page.uploads().stream().filter(u->entry.key.equals(u.key())).forEach(u->uploads.add(u.uploadId()));
            if (!Boolean.TRUE.equals(page.isTruncated())) return uploads;
            keyMarker=page.nextKeyMarker();
            idMarker=page.nextUploadIdMarker();
            if (keyMarker==null || keyMarker.isBlank()) throw StorageFailure.conflict();
        } while (true);
    }
}
