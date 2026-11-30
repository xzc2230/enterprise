package com.ruoyi.aws.storage;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.FileObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

/** Server-side, create-only copies for a browser GET against mutable S3 null versions. */
final class S3PublicationSnapshot {
    private static final long SINGLE_COPY_LIMIT=5L*1024*1024*1024;
    private static final long RANGE_BYTES=64L*1024*1024;

    private S3PublicationSnapshot() {}

    static String key(FileObject file) {
        String source=file.getObjectKey();
        int objects=source.lastIndexOf("/objects/");
        String root=objects<0 ? "" : source.substring(0,objects+1);
        try {
            String identity=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
            return root+".file-center/published/"+identity+"/"+file.getSha256();
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    static S3ObjectGateway.Publication ensure(S3Client s3,AwsStorageConfig c,FileObject f,String sourceKey,String sourceVersion,
                                               String sourceEtag,String key,Runnable renew) {
        if (sourceEtag==null || sourceEtag.isBlank() || f.getSha256()==null || f.getSizeBytes()==null)
            throw new S3ObjectGateway.IntegrityFailure();
        renew.run();
        var proof=Map.of("published-sha256",f.getSha256(),"source-etag",Base64.getUrlEncoder().withoutPadding()
                .encodeToString(sourceEtag.getBytes(StandardCharsets.UTF_8)));
        var current=find(s3,c,key);
        if (current==null) {
            try {
                if (f.getSizeBytes()<=SINGLE_COPY_LIMIT) {
                    var request=CopyObjectRequest.builder().sourceBucket(c.getBucket()).sourceKey(sourceKey).sourceVersionId(sourceVersion)
                            .destinationBucket(c.getBucket()).destinationKey(key).copySourceIfMatch(sourceEtag)
                            .expectedSourceBucketOwner(c.getVerifiedAccountId()).expectedBucketOwner(c.getVerifiedAccountId())
                            .metadataDirective(MetadataDirective.REPLACE).metadata(proof).contentType(f.getContentType())
                            .overrideConfiguration(o->o.putHeader("If-None-Match","*"));
                    if (c.getKmsKeyId()!=null) request.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(c.getKmsKeyId());
                    s3.copyObject(request.build());
                } else copyRanges(s3,c,f,sourceKey,sourceVersion,key,sourceEtag,proof,renew);
            } catch (S3Exception race) {
                boolean missingUpload=missingUpload(race);
                if (!missingUpload && race.statusCode()!=412) throw race;
                current=find(s3,c,key);
                if (missingUpload && current==null) throw software.amazon.awssdk.core.exception.SdkClientException.create("Snapshot completion not visible yet",race);
            }
            if (current==null) current=find(s3,c,key);
        }
        if (current==null || current.contentLength()!=f.getSizeBytes().longValue() || current.eTag()==null
                || !current.metadata().entrySet().containsAll(proof.entrySet())) throw new S3ObjectGateway.IntegrityFailure();
        return new S3ObjectGateway.Publication(key,current.versionId(),current.eTag());
    }

    private static boolean missingUpload(S3Exception e) {
        return e instanceof NoSuchUploadException || e.awsErrorDetails()!=null && "NoSuchUpload".equals(e.awsErrorDetails().errorCode());
    }

    private static HeadObjectResponse find(S3Client s3,AwsStorageConfig c,String key) {
        try { return s3.headObject(r->r.bucket(c.getBucket()).key(key).expectedBucketOwner(c.getVerifiedAccountId())); }
        catch (S3Exception e) { if (e.statusCode()==404) return null; throw e; }
    }

    private static void copyRanges(S3Client s3,AwsStorageConfig c,FileObject f,String sourceKey,String sourceVersion,String key,String etag,Map<String,String> proof,Runnable renew) {
        String bucket=c.getBucket(),owner=c.getVerifiedAccountId();
        renew.run();
        var create=CreateMultipartUploadRequest.builder().bucket(bucket).key(key).expectedBucketOwner(owner)
                .contentType(f.getContentType()).metadata(proof);
        if (c.getKmsKeyId()!=null) create.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(c.getKmsKeyId());
        String id=s3.createMultipartUpload(create.build()).uploadId();
        var completed=new ArrayList<CompletedPart>();
        try {
            for (long start=0;start<f.getSizeBytes();start+=RANGE_BYTES) {
                renew.run();
                int number=completed.size()+1;
                String range="bytes="+start+"-"+Math.min(start+RANGE_BYTES-1,f.getSizeBytes()-1);
                var part=s3.uploadPartCopy(r->r.sourceBucket(bucket).sourceKey(sourceKey).sourceVersionId(sourceVersion).copySourceIfMatch(etag)
                        .destinationBucket(bucket).destinationKey(key).uploadId(id).partNumber(number).copySourceRange(range)
                        .expectedBucketOwner(owner).expectedSourceBucketOwner(owner));
                completed.add(CompletedPart.builder().partNumber(number).eTag(part.copyPartResult().eTag()).build());
            }
            renew.run();
            s3.completeMultipartUpload(r->r.bucket(bucket).key(key).uploadId(id).expectedBucketOwner(owner).ifNoneMatch("*")
                    .multipartUpload(parts->parts.parts(completed)));
        } catch (RuntimeException failure) {
            if (failure instanceof S3Exception response && missingUpload(response)) throw response;
            try { S3ObjectGateway.abortCopy(s3,c,key,id); }
            catch (RuntimeException abort) { failure.addSuppressed(abort); }
            throw failure;
        }
    }
}
