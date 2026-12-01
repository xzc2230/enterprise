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
    private static final long MIN_RANGE_SOURCE_BYTES=5L*1024*1024;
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

    static String generation(String key) {
        var parts=key.split("/");
        if (parts.length<3) return null;
        try { return UUID.fromString(parts[parts.length-2]).toString(); }
        catch (IllegalArgumentException legacyKey) { return null; }
    }

    static S3ObjectGateway.Publication ensure(S3Client s3,AwsStorageConfig source,AwsStorageConfig c,FileObject f,String sourceKey,String sourceVersion,
                                               String sourceEtag,String key,Runnable renew) {
        if (sourceEtag==null || sourceEtag.isBlank() || f.getSha256()==null || f.getSizeBytes()==null)
            throw new S3ObjectGateway.IntegrityFailure();
        renew.run();
        var proof=new HashMap<String,String>();
        proof.put("published-sha256",f.getSha256());
        proof.put("source-etag",Base64.getUrlEncoder().withoutPadding().encodeToString(sourceEtag.getBytes(StandardCharsets.UTF_8)));
        String nonce=generation(key);
        if (nonce!=null) {
            var versioning=s3.getBucketVersioning(r->r.bucket(c.getBucket()).expectedBucketOwner(c.getVerifiedAccountId()));
            if (versioning==null || versioning.status()==BucketVersioningStatus.UNKNOWN_TO_SDK_VERSION) throw new S3ObjectGateway.UnprovenVersion();
            if (versioning.status()!=BucketVersioningStatus.ENABLED) ReservedPrefixPolicy.require(s3,c,key);
            proof.put("publication-generation",nonce);
        }
        if (find(s3,c,key,null)!=null) throw new S3ObjectGateway.UnprovenVersion();
        S3ObjectGateway.Publication receipt;
        try {
            // Multipart snapshots also distinguish a subsequent ordinary CopyObject or PUT of identical bytes.
            if (f.getSizeBytes()==0 || (nonce==null && f.getSizeBytes()<=SINGLE_COPY_LIMIT)) {
                var request=CopyObjectRequest.builder().sourceBucket(source.getBucket()).sourceKey(sourceKey).sourceVersionId(sourceVersion)
                        .destinationBucket(c.getBucket()).destinationKey(key).copySourceIfMatch(sourceEtag)
                        .expectedSourceBucketOwner(source.getVerifiedAccountId()).expectedBucketOwner(c.getVerifiedAccountId())
                        .metadataDirective(MetadataDirective.REPLACE).metadata(proof).contentType(f.getContentType())
                        .overrideConfiguration(o->o.putHeader("If-None-Match","*"));
                if (c.getKmsKeyId()!=null) request.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(c.getKmsKeyId());
                var written=s3.copyObject(request.build());
                receipt=new S3ObjectGateway.Publication(key,written.versionId(),written.copyObjectResult().eTag(),
                        written.copyObjectResult().lastModified()==null ? null : written.copyObjectResult().lastModified().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
            } else receipt=copyRanges(s3,source,c,f,sourceKey,sourceVersion,key,sourceEtag,proof,renew);
        } catch (S3Exception race) {
            boolean missingUpload=missingUpload(race);
            if (!missingUpload && race.statusCode()!=412) throw race;
            if (find(s3,c,key,null)!=null) throw new S3ObjectGateway.UnprovenVersion();
            throw software.amazon.awssdk.core.exception.SdkClientException.create("Snapshot completion not visible yet",race);
        }
        return receipt;
    }

    static S3ObjectGateway.Publication verify(S3Client s3,AwsStorageConfig c,FileObject f,S3ObjectGateway.Publication receipt,String sourceEtag) {
        String nonce=generation(receipt.key());
        if (nonce!=null && !S3ObjectGateway.immutableVersion(receipt.version())) ReservedPrefixPolicy.require(s3,c,receipt.key());
        var current=find(s3,c,receipt.key(),receipt.version());
        if (current==null || (nonce!=null && !nonce.equals(current.metadata().get("publication-generation")))
                || (receipt.modifiedAt()!=null && !receipt.modifiedAt().equals(current.lastModified()))
                || receipt.etag()==null || !receipt.etag().equals(current.eTag())
                || !Objects.equals(receipt.version(),current.versionId()) || current.contentLength()!=f.getSizeBytes().longValue()
                || !f.getSha256().equals(current.metadata().get("published-sha256"))
                || !Base64.getUrlEncoder().withoutPadding().encodeToString(sourceEtag.getBytes(StandardCharsets.UTF_8))
                        .equals(current.metadata().get("source-etag"))) throw new S3ObjectGateway.UnprovenVersion();
        return new S3ObjectGateway.Publication(receipt.key(),receipt.version(),receipt.etag(),current.lastModified());
    }

    private static boolean missingUpload(S3Exception e) {
        return e instanceof NoSuchUploadException || e.awsErrorDetails()!=null && "NoSuchUpload".equals(e.awsErrorDetails().errorCode());
    }

    private static HeadObjectResponse find(S3Client s3,AwsStorageConfig c,String key,String version) {
        try { return s3.headObject(r->r.bucket(c.getBucket()).key(key).versionId(version).expectedBucketOwner(c.getVerifiedAccountId())); }
        catch (S3Exception e) {
            if (e.statusCode()==404) return null;
            if (e.statusCode()==405 && version!=null) throw new S3ObjectGateway.UnprovenVersion();
            throw e;
        }
    }

    private static S3ObjectGateway.Publication copyRanges(S3Client s3,AwsStorageConfig source,AwsStorageConfig c,FileObject f,String sourceKey,String sourceVersion,String key,String etag,Map<String,String> proof,Runnable renew) {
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
                var request=UploadPartCopyRequest.builder().sourceBucket(source.getBucket()).sourceKey(sourceKey)
                        .sourceVersionId(sourceVersion).copySourceIfMatch(etag).destinationBucket(bucket).destinationKey(key)
                        .uploadId(id).partNumber(number).expectedBucketOwner(owner).expectedSourceBucketOwner(source.getVerifiedAccountId());
                if (f.getSizeBytes()>MIN_RANGE_SOURCE_BYTES)
                    request.copySourceRange("bytes="+start+"-"+Math.min(start+RANGE_BYTES-1,f.getSizeBytes()-1));
                var part=s3.uploadPartCopy(request.build());
                completed.add(CompletedPart.builder().partNumber(number).eTag(part.copyPartResult().eTag()).build());
            }
            renew.run();
            var written=s3.completeMultipartUpload(r->r.bucket(bucket).key(key).uploadId(id).expectedBucketOwner(owner).ifNoneMatch("*")
                    .multipartUpload(parts->parts.parts(completed)));
            return new S3ObjectGateway.Publication(key,written.versionId(),written.eTag());
        } catch (RuntimeException failure) {
            if (failure instanceof S3Exception response && missingUpload(response)) throw response;
            try { S3ObjectGateway.abortCopy(s3,c,key,id); }
            catch (RuntimeException abort) { failure.addSuppressed(abort); }
            throw failure;
        }
    }
}
