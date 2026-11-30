package com.ruoyi.aws.storage;

import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.dto.UploadCompleteRequest.Part;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

@Component
public class S3ObjectGateway {
    public record Signed(String url,Instant expiresAt) {}
    public record Identity(String version,String etag,long length,String contentType,Map<String,String> metadata,
                           String fullSha256) {}
    public static final class UnsupportedChecksum extends RuntimeException {}
    public static final class IntegrityFailure extends RuntimeException {}

    private final S3ClientFactory clients;
    public S3ObjectGateway(S3ClientFactory clients) { this.clients=clients; }

    // The immutable key is reserved and committed before Create. Discover a lost response on retry.
    public String open(AwsStorageConfig c,FileObject f,String nonce) {
        try (var s3 = clients.create(c)) {
            var ids = sessions(s3,c,f);
            if (!ids.isEmpty()) {
                for (int i=1; i<ids.size(); i++) abortOne(s3,c,f,ids.get(i));
                return ids.getFirst();
            }
            var req = CreateMultipartUploadRequest.builder().bucket(c.getBucket()).key(f.getObjectKey())
                    .expectedBucketOwner(c.getVerifiedAccountId()).contentType(f.getContentType())
                    .metadata(Map.of("sha256",f.getSha256(),"upload-session",nonce));
            if (c.getKmsKeyId()!=null) req.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(c.getKmsKeyId());
            return s3.createMultipartUpload(req.build()).uploadId();
        }
    }

    private List<String> sessions(S3Client s3,AwsStorageConfig c,FileObject f) {
        var exact = new ArrayList<String>();
        for (var page : s3.listMultipartUploadsPaginator(r->r.bucket(c.getBucket()).prefix(f.getObjectKey())
                .expectedBucketOwner(c.getVerifiedAccountId()))) {
            for (var u : page.uploads()) if (f.getObjectKey().equals(u.key())) exact.add(u.uploadId());
        }
        return exact;
    }

    public Signed sign(AwsStorageConfig c,FileObject f,String remote,int part,long length) {
        try (var signer = clients.presigner(c)) {
            var signed = signer.presignUploadPart(p->p.signatureDuration(Duration.ofMinutes(15))
                    .uploadPartRequest(r->r.bucket(c.getBucket()).key(f.getObjectKey()).uploadId(remote)
                            .partNumber(part).contentLength(length)));
            clients.checkPresignedDestination(c,signed.httpRequest().getUri());
            return new Signed(signed.url().toExternalForm(),signed.expiration());
        }
    }

    public void abort(AwsStorageConfig c,FileObject f,String remote) {
        try (var s3 = clients.create(c)) {
            if (remote!=null) abortOne(s3,c,f,remote);
            abortRemaining(s3,c,f);
        }
    }

    public void cleanup(AwsStorageConfig c,FileObject f,String nonce,String remote,String version) {
        abort(c,f,remote);
        try (var s3=clients.create(c)) {
            var h=head(s3,c,f,version);
            boolean owned=deleteOwned(s3,c,f,nonce,h);
            if (version!=null || (owned && h.version()==null)) return;
            // Completion may have succeeded before its version ID reached the database.
            for (var page:s3.listObjectVersionsPaginator(r->r.bucket(c.getBucket()).prefix(f.getObjectKey())
                    .expectedBucketOwner(c.getVerifiedAccountId()))) {
                for (var candidate:page.versions()) {
                    if (f.getObjectKey().equals(candidate.key()) && (h==null || !Objects.equals(h.version(),candidate.versionId())))
                        deleteOwned(s3,c,f,nonce,head(s3,c,f,candidate.versionId()));
                }
            }
        }
    }

    private static boolean deleteOwned(S3Client s3,AwsStorageConfig c,FileObject f,String nonce,Identity h) {
        if (h==null || !nonce.equals(h.metadata().get("upload-session"))) return false;
        s3.deleteObject(r->r.bucket(c.getBucket()).key(f.getObjectKey()).versionId(h.version()).ifMatch(h.etag())
                .expectedBucketOwner(c.getVerifiedAccountId()));
        return true;
    }

    private void abortRemaining(S3Client s3,AwsStorageConfig c,FileObject f) {
        for (var id:sessions(s3,c,f)) abortOne(s3,c,f,id);
    }

    private static void abortOne(S3Client s3,AwsStorageConfig c,FileObject f,String remote) {
        // An in-flight PUT can finish after AbortMultipartUpload. Reconcile this exact ID.
        for (int attempt=0;attempt<3;attempt++) {
            try {
                s3.abortMultipartUpload(r->r.bucket(c.getBucket()).key(f.getObjectKey()).uploadId(remote)
                        .expectedBucketOwner(c.getVerifiedAccountId()));
                var remaining=s3.listParts(r->r.bucket(c.getBucket()).key(f.getObjectKey()).uploadId(remote)
                        .expectedBucketOwner(c.getVerifiedAccountId()).maxParts(1));
                if (remaining.parts().isEmpty() && !Boolean.TRUE.equals(remaining.isTruncated())) return;
            } catch (S3Exception e) {
                if (e.statusCode()==404 && (e.awsErrorDetails()==null || "NoSuchUpload".equals(e.awsErrorDetails().errorCode()))) return;
                throw e;
            }
        }
        throw software.amazon.awssdk.core.exception.SdkClientException.create("Multipart abort remains in progress");
    }

    /** S3's partitioned ETag identifies the completion. Only S3 FULL_OBJECT SHA256 is a content digest. */
    public Identity complete(AwsStorageConfig c,FileObject f,String remote,List<Part> parts,long partSize) {
        try (var s3 = clients.create(c)) {
            Identity existing = head(s3,c,f,null);
            if (existing!=null) {
                abortRemaining(s3,c,f);
                return existing;
            }
            var listed = new HashMap<Integer,software.amazon.awssdk.services.s3.model.Part>();
            for (var page : s3.listPartsPaginator(r->r.bucket(c.getBucket()).key(f.getObjectKey())
                    .uploadId(remote).expectedBucketOwner(c.getVerifiedAccountId()))) {
                for (var part : page.parts()) listed.put(part.partNumber(),part);
            }
            var completed = new ArrayList<CompletedPart>();
            for (var requested : parts) {
                var part = listed.get(requested.partNumber());
                long expected = Math.min(partSize,f.getSizeBytes()-(requested.partNumber()-1)*partSize);
                if (part==null || part.size()!=expected || !unquote(part.eTag()).equals(unquote(requested.etag())))
                    throw new IntegrityFailure();
                completed.add(CompletedPart.builder().partNumber(part.partNumber()).eTag(part.eTag()).build());
            }
            var response = s3.completeMultipartUpload(r->r.bucket(c.getBucket()).key(f.getObjectKey()).uploadId(remote)
                    .expectedBucketOwner(c.getVerifiedAccountId()).ifNoneMatch("*").multipartUpload(m->m.parts(completed)));
            Identity actual = head(s3,c,f,response.versionId());
            if (actual==null || !Objects.equals(response.eTag(),actual.etag())) throw new IntegrityFailure();
            abortRemaining(s3,c,f);
            return actual;
        } catch (S3Exception failure) {
            String code=failure.awsErrorDetails()==null ? "" : failure.awsErrorDetails().errorCode();
            if ("NoSuchUpload".equals(code)) {
                Identity recovered=head(c,f,null);
                if (recovered!=null) {
                    abort(c,f,null);
                    return recovered;
                }
                throw new IntegrityFailure();
            }
            if (code!=null && Set.of("InvalidPart","InvalidPartOrder","EntityTooSmall","BadDigest").contains(code))
                throw new IntegrityFailure();
            throw failure;
        }
    }

    public Identity head(AwsStorageConfig c,FileObject f,String version) {
        try (var s3 = clients.create(c)) { return head(s3,c,f,version); }
    }
    private static Identity head(S3Client s3,AwsStorageConfig c,FileObject f,String version) {
        try {
            var h = s3.headObject(r->r.bucket(c.getBucket()).key(f.getObjectKey()).versionId(version)
                    .expectedBucketOwner(c.getVerifiedAccountId()).checksumMode(ChecksumMode.ENABLED));
            String digest = h.checksumType()==ChecksumType.FULL_OBJECT && h.checksumSHA256()!=null
                    ? HexFormat.of().formatHex(Base64.getDecoder().decode(h.checksumSHA256())) : null;
            return new Identity(h.versionId(),h.eTag(),h.contentLength(),h.contentType(),h.metadata(),digest);
        } catch (S3Exception e) {
            if (e.statusCode()==404) return null;
            throw e;
        }
    }
    static String unquote(String value) {
        return value.length()>=2 && value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1,value.length()-1) : value;
    }
}
