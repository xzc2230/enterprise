package com.ruoyi.aws.storage;

import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.dto.UploadCompleteRequest.Part;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@Component
public class S3ObjectGateway {
    public record Signed(String url,Instant expiresAt) {}
    public record SignedPart(int partNumber,String url,Instant expiresAt) {}
    public record SignedPut(String url,Map<String,String> headers) {}
    public record Identity(String version,String etag,long length,String contentType,Map<String,String> metadata,
                           String fullSha256,Instant modifiedAt) {
        public Identity(String version,String etag,long length,String contentType,Map<String,String> metadata,String fullSha256) {
            this(version,etag,length,contentType,metadata,fullSha256,null);
        }
    }
    public static final class UnprovenVersion extends RuntimeException {}
    public record SignedGet(String url,Instant expiresAt,boolean isBrowserExecutable) {}
    public record Publication(String key,String version,String etag,Instant modifiedAt) {
        public Publication(String key,String version,String etag) { this(key,version,etag,null); }
    }
    public record Generation(String key,String etag,String metadataName,String nonce,Instant modifiedAt) {}
    public static final class UnsupportedChecksum extends RuntimeException {}
    public static final class IntegrityFailure extends RuntimeException {}
    public static final class NameExists extends RuntimeException {
        public NameExists() { super("An S3 object already uses this name"); }
    }
    private static final String FOLDER_MARKER = "file-center-folder";

    @org.springframework.beans.factory.annotation.Autowired @org.springframework.context.annotation.Lazy
    private com.ruoyi.aws.service.PublicationLocations locations;
    private final S3ClientFactory clients;
    public S3ObjectGateway(S3ClientFactory clients) { this.clients=clients; }

    public String streamObjectSha256(AwsStorageConfig config,FileObject file,Identity expected,java.util.function.LongConsumer progress) {
        return new S3StreamObjectChecksum(clients).digest(config,file,expected,progress);
    }

    public void createFolderMarker(AwsStorageConfig c,String key) {
        try (var s3=clients.create(c)) {
            createFolderMarker(s3,c,key);
        }
    }

    public void createFolderMarker(S3Client s3,AwsStorageConfig c,String key) {
        var request=PutObjectRequest.builder().bucket(c.getBucket()).key(key)
                .expectedBucketOwner(c.getVerifiedAccountId()).ifNoneMatch("*")
                .contentType("application/x-directory").metadata(Map.of(FOLDER_MARKER,"1"));
        if (c.getKmsKeyId()!=null)
            request.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(c.getKmsKeyId());
        try {
            s3.putObject(request.build(),RequestBody.empty());
        } catch (S3Exception failure) {
            if (failure.statusCode()!=412) throw failure;
            // A lost write response may leave a marker when the database rolls back.
            var marker=metadataHead(s3,c,key);
            if (marker==null || !Long.valueOf(0).equals(marker.contentLength())
                    || !"1".equals(marker.metadata().get(FOLDER_MARKER))) throw new NameExists();
        }
    }

    public void removeFolderMarker(AwsStorageConfig config,String key) {
        if (!key.endsWith("/") || !key.contains("/objects/by-folder/")) throw new UnprovenVersion();
        try (var s3=clients.create(config)) {
            for (int attempt=0;attempt<8;attempt++) {
                var marker=metadataHead(s3,config,key);
                if (marker==null) {
                    s3.headBucket(r->r.bucket(config.getBucket()).expectedBucketOwner(config.getVerifiedAccountId()));
                    return;
                }
                if (!Long.valueOf(0).equals(marker.contentLength()) || !"1".equals(marker.metadata().get(FOLDER_MARKER))
                        || marker.eTag()==null || marker.eTag().isBlank()) throw new UnprovenVersion();
                String version=marker.versionId();
                if (!immutableVersion(version)) {
                    // The null generation requires a bucket policy protecting conditional writes.
                    ReservedPrefixPolicy.require(s3,config,key);
                    var versioning=s3.getBucketVersioning(r->r.bucket(config.getBucket())
                            .expectedBucketOwner(config.getVerifiedAccountId()));
                    if (versioning.status()==BucketVersioningStatus.UNKNOWN_TO_SDK_VERSION) throw new UnprovenVersion();
                    version=versioning.status()==null ? null : "null";
                }
                var delete=DeleteObjectRequest.builder().bucket(config.getBucket()).key(key)
                        .expectedBucketOwner(config.getVerifiedAccountId()).versionId(version);
                if (!immutableVersion(version)) delete.ifMatch(marker.eTag());
                s3.deleteObject(delete.build());
            }
            throw new UnprovenVersion();
        }
    }

    private static HeadObjectResponse metadataHead(S3Client s3,AwsStorageConfig c,String key) {
        try {
            return s3.headObject(r->r.bucket(c.getBucket()).key(key).expectedBucketOwner(c.getVerifiedAccountId()));
        } catch (S3Exception failure) {
            if (failure.statusCode()==404) return null;
            throw failure;
        }
    }

    private static boolean namedKey(FileObject file) {
        return file.getObjectKey().contains("/objects/by-folder/");
    }

    // The key is reserved and committed before Create. Legacy unique keys can recover a lost response by listing.
    public String open(AwsStorageConfig c,FileObject f,String nonce) {
        try (var s3 = clients.create(c)) {
            var mode=s3.getBucketVersioning(r->r.bucket(c.getBucket()).expectedBucketOwner(c.getVerifiedAccountId()));
            if (mode.status()!=BucketVersioningStatus.ENABLED) ReservedPrefixPolicy.require(s3,c,f.getObjectKey());
            if (namedKey(f) && metadataHead(s3,c,f.getObjectKey())!=null) throw new NameExists();
            var ids = sessions(s3,c,f);
            if (!ids.isEmpty()) {
                // Another multipart upload can exist at a name reused after a database-only deletion.
                if (namedKey(f)) throw new NameExists();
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
            return sign(signer,c,f,remote,part,length);
        }
    }

    public List<SignedPart> signParts(AwsStorageConfig c,FileObject f,String remote,List<Long> lengths) {
        try (var signer = clients.presigner(c)) {
            var parts = new ArrayList<SignedPart>(lengths.size());
            for (int i = 0; i < lengths.size(); i++) {
                var signed = sign(signer,c,f,remote,i+1,lengths.get(i));
                parts.add(new SignedPart(i+1,signed.url(),signed.expiresAt()));
            }
            return parts;
        }
    }

    public List<Part> uploadedParts(AwsStorageConfig c,FileObject f,String remote,List<Long> lengths) {
        try (var client = clients.create(c)) {
            var result = new ArrayList<Part>();
            for (var page : client.listPartsPaginator(r -> r.bucket(c.getBucket()).key(f.getObjectKey())
                    .uploadId(remote).expectedBucketOwner(c.getVerifiedAccountId()))) {
                for (var part : page.parts()) {
                    int number = part.partNumber();
                    if (number >= 1 && number <= lengths.size() && lengths.get(number-1).equals(part.size())
                            && part.eTag() != null && !part.eTag().isBlank())
                        result.add(new Part(number,part.eTag()));
                }
            }
            return result;
        } catch (S3Exception failure) {
            // Some existing storage roles allow multipart writes but cannot list parts.
            if (failure.statusCode() == 403) return List.of();
            throw failure;
        }
    }

    private Signed sign(S3Presigner signer,AwsStorageConfig c,FileObject f,String remote,int part,long length) {
        var signed = signer.presignUploadPart(p->p.signatureDuration(Duration.ofMinutes(15))
                .uploadPartRequest(r->r.bucket(c.getBucket()).key(f.getObjectKey()).uploadId(remote)
                        .partNumber(part).contentLength(length)));
        clients.checkPresignedDestination(c,signed.httpRequest().getUri());
        return new Signed(signed.url().toExternalForm(),signed.expiration());
    }

    public boolean supportsDirectPut(AwsStorageConfig config) {
        try (var s3=clients.create(config)) {
            return s3.getBucketVersioning(r->r.bucket(config.getBucket()).expectedBucketOwner(config.getVerifiedAccountId()))
                    .status()==BucketVersioningStatus.ENABLED;
        }
    }

    public SignedPut signPut(AwsStorageConfig config,FileObject file,String nonce,Duration lifetime) {
        String checksum=Base64.getEncoder().encodeToString(HexFormat.of().parseHex(file.getSha256()));
        var request=PutObjectRequest.builder().bucket(config.getBucket()).key(file.getObjectKey())
                .expectedBucketOwner(config.getVerifiedAccountId()).contentType(file.getContentType())
                .ifNoneMatch("*").checksumSHA256(checksum)
                .metadata(Map.of("sha256",file.getSha256(),"upload-session",nonce));
        if (config.getKmsKeyId()!=null)
            request.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(config.getKmsKeyId());
        try (var signer=clients.presigner(config)) {
            var signed=signer.presignPutObject(p->p.signatureDuration(lifetime).putObjectRequest(request.build()));
            clients.checkPresignedDestination(config,signed.httpRequest().getUri());
            var headers=new LinkedHashMap<String,String>();
            signed.signedHeaders().forEach((name,values)->{
                if (!name.equalsIgnoreCase("host")) headers.put(name,String.join(",",values));
            });
            if (headers.keySet().stream().noneMatch(name->name.equalsIgnoreCase("Content-Type")))
                headers.put("Content-Type",file.getContentType());
            return new SignedPut(signed.url().toExternalForm(),Map.copyOf(headers));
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
            if (f.getSha256()!=null) {
                var snapshot=new FileObject();
                snapshot.setObjectKey(S3PublicationSnapshot.key(f));
                abortRemaining(s3,c,snapshot);
                // A prior worker may have copied the object immediately before losing the database write.
                // Hand inaccessible publications to the same durable manual review as ambiguous source versions.
                if (head(s3,c,snapshot,null)!=null) throw new UnprovenVersion();
            }
            var h=head(s3,c,f,version);
            if (version!=null && !version.equals("null")) {
                deleteOwned(s3,c,f,nonce,h);
                return;
            }
            // COPY and restore inherit user metadata. A nonce is not provider proof of the original version.
            Set<String> candidates=new HashSet<>();
            if (h!=null && nonce.equals(h.metadata().get("upload-session"))) candidates.add(h.version());
            for (var page:s3.listObjectVersionsPaginator(r->r.bucket(c.getBucket()).prefix(f.getObjectKey())
                    .expectedBucketOwner(c.getVerifiedAccountId()))) {
                for (var candidate:page.versions()) {
                    if (!f.getObjectKey().equals(candidate.key()) || candidates.contains(candidate.versionId())) continue;
                    var v=head(s3,c,f,candidate.versionId());
                    if (v!=null && nonce.equals(v.metadata().get("upload-session"))) candidates.add(candidate.versionId());
                }
            }
            if (!candidates.isEmpty()) throw new UnprovenVersion();
        }
    }

    private static boolean deleteOwned(S3Client s3,AwsStorageConfig c,FileObject f,String nonce,Identity h) {
        if (h==null || !nonce.equals(h.metadata().get("upload-session"))) return false;
        if (!immutableVersion(h.version())) throw new UnprovenVersion();
        removeExact(s3,c,f,h.version(),h.etag());
        return true;
    }

    private void abortRemaining(S3Client s3,AwsStorageConfig c,FileObject f) {
        if (namedKey(f)) return;
        for (var id:sessions(s3,c,f)) abortOne(s3,c,f,id);
    }

    static void abortCopy(S3Client s3,AwsStorageConfig c,String key,String remote) {
        var file=new FileObject();
        file.setObjectKey(key);
        abortOne(s3,c,file,remote);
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
        return complete(c,f,remote,parts,partSize,receipt->{});
    }

    public Identity complete(AwsStorageConfig c,FileObject f,String remote,List<Part> parts,long partSize,
                             java.util.function.Consumer<Publication> recordResponse) {
        try (var s3 = clients.create(c)) {
            Identity existing = head(s3,c,f,null);
            if (existing!=null) {
                abortOne(s3,c,f,remote);
                abortRemaining(s3,c,f);
                if (namedKey(f) && !existing.metadata().containsKey("upload-session")) throw new NameExists();
                throw new UnprovenVersion();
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
            recordResponse.accept(new Publication(f.getObjectKey(),response.versionId(),response.eTag()));
            Identity actual = head(c,f,response.versionId());
            if (actual==null || !Objects.equals(response.versionId(),actual.version()) || !Objects.equals(response.eTag(),actual.etag())) throw new IntegrityFailure();
            abortRemaining(s3,c,f);
            return actual;
        } catch (S3Exception failure) {
            String code=failure.awsErrorDetails()==null ? "" : failure.awsErrorDetails().errorCode();
            if (namedKey(f) && failure.statusCode()==412 && "PreconditionFailed".equals(code)) {
                abort(c,f,remote);
                throw new NameExists();
            }
            if ("NoSuchUpload".equals(code)) {
                Identity recovered=head(c,f,null);
                if (recovered!=null) {
                    abort(c,f,null);
                    throw new UnprovenVersion();
                }
                throw new IntegrityFailure();
            }
            if (code!=null && Set.of("InvalidPart","InvalidPartOrder","EntityTooSmall","BadDigest").contains(code))
                throw new IntegrityFailure();
            throw failure;
        }
    }

    public static String legacySnapshotKey(FileObject f) { return S3PublicationSnapshot.key(f); }
    public static String attemptKey(FileObject f,String identity) {
        String key=legacySnapshotKey(f);
        return key.substring(0,key.lastIndexOf('/')+1)+identity+"/"+f.getSha256();
    }

    public record CopyEvidence(boolean versioned,String version,String etag) {}

    /** Validate a trusted CopyObject/CompleteMultipartUpload response against its exact target. */
    public CopyEvidence inspectMigrationCopy(AwsStorageConfig dest,FileObject source,String version,String etag) {
        return inspectMigrationCopy(dest,source,source.readKey(),version,etag);
    }
    public CopyEvidence inspectMigrationCopy(AwsStorageConfig dest,FileObject source,String copiedKey,String version,String etag) {
        try (var s3=clients.create(dest)) {
            boolean versioned=s3.getBucketVersioning(r->r.bucket(dest.getBucket()).expectedBucketOwner(dest.getVerifiedAccountId()))
                    .status()==BucketVersioningStatus.ENABLED;
            if (etag==null || etag.isBlank() || (versioned && !immutableVersion(version))) throw new IntegrityFailure();
            var physical=new FileObject();
            physical.setObjectKey(copiedKey);
            var observed=head(s3,dest,physical,version,etag);
            if (observed==null || !etag.equals(observed.etag()) || !Objects.equals(version,observed.version())
                    || source.getSizeBytes()==null || source.getSizeBytes()!=observed.length()) throw new IntegrityFailure();
            return new CopyEvidence(versioned,observed.version(),observed.etag());
        } catch (S3Exception failure) {
            if (failure.statusCode()==412) throw new IntegrityFailure();
            throw failure;
        }
    }

    public static boolean immutableVersion(String version) { return version!=null && !"null".equals(version); }

    public Publication publishSnapshot(AwsStorageConfig c,FileObject f,String physical,String version,String etag,String key,Runnable renew) {
        try (var s3=clients.create(c)) { return S3PublicationSnapshot.ensure(s3,c,c,f,physical,version,etag,key,renew); }
    }

    public Publication stageMigration(AwsStorageConfig source,AwsStorageConfig target,FileObject f,String sourceKey,
                                      String version,String etag,String key,Runnable renew) {
        clients.requireSharedS3Service(source,target);
        try (var s3=clients.create(target)) { return S3PublicationSnapshot.ensure(s3,source,target,f,sourceKey,version,etag,key,renew); }
    }

    public Publication verifySnapshot(AwsStorageConfig c,FileObject f,Publication receipt,String sourceEtag) {
        try (var s3=clients.create(c)) { return S3PublicationSnapshot.verify(s3,c,f,receipt,sourceEtag); }
    }

    private Publication published(AwsStorageConfig c,FileObject f) {
        requirePublished(c,f);
        if (immutableVersion(f.getObjectVersionId()) || f.getPublishedObjectKey()!=null)
            return new Publication(f.readKey(),f.getObjectVersionId(),f.getEtag());
        // Legacy rows acquire their create-only snapshot before releasing a browser URL.
        if (locations==null) throw com.ruoyi.aws.service.StorageFailure.metadataConflict();
        return locations.legacy(this,c,f);
    }

    /** A bare Location is sufficient for either immutable addressing scheme. */
    public SignedGet signPublishedGet(AwsStorageConfig c,FileObject f,Duration lifetime) {
        return signPublishedGet(c,f,lifetime,null);
    }

    public SignedGet signPublishedGet(AwsStorageConfig c,FileObject f,Duration maximum,Instant grantDeadline) {
        var location=published(c,f);
        try (var signer=clients.presigner(c)) {
            // Credential and endpoint setup may block before the SDK chooses its signing instant.
            Duration lifetime=grantDeadline==null?maximum:Duration.ofSeconds(Math.min(maximum.toSeconds(),
                    Duration.between(Instant.now(),grantDeadline).toSeconds()));
            if (lifetime.isZero() || lifetime.isNegative()) throw com.ruoyi.aws.service.StorageFailure.invalidGrant();
            var signed=signer.presignGetObject(p->p.signatureDuration(lifetime).getObjectRequest(r->r.bucket(c.getBucket())
                    .key(location.key()).versionId(location.version()).responseContentDisposition("attachment")));
            if (!signed.isBrowserExecutable()) throw new IllegalStateException("S3 download requires additional headers");
            clients.checkPresignedDestination(c,signed.httpRequest().getUri());
            var expiry=signed.expiration();
            if (grantDeadline!=null) {
                // S3 enforces the SigV4 query on the wire, including its second-resolution signing date.
                var query=signed.httpRequest().rawQueryParameters();
                String date=queryValue(query,"X-Amz-Date"), seconds=queryValue(query,"X-Amz-Expires");
                var issued=Instant.from(SIGNATURE_DATE.parse(date));
                long ttl=Long.parseLong(seconds);
                var wireExpiry=issued.plusSeconds(ttl);
                if (ttl<1 || ttl>maximum.toSeconds() || wireExpiry.isAfter(grantDeadline)
                        || !Instant.now().isBefore(wireExpiry)) throw com.ruoyi.aws.service.StorageFailure.invalidGrant();
                if (wireExpiry.isBefore(expiry)) expiry=wireExpiry;
            }
            return new SignedGet(signed.url().toExternalForm(),expiry,true);
        }
    }

    private static final java.time.format.DateTimeFormatter SIGNATURE_DATE=java.time.format.DateTimeFormatter
            .ofPattern("uuuuMMdd'T'HHmmssX",Locale.ROOT).withResolverStyle(java.time.format.ResolverStyle.STRICT);

    private static String queryValue(Map<String,List<String>> query,String name) {
        var values=query.get(name);
        if (values==null || values.size()!=1) throw new IllegalStateException("Invalid signed download lifetime");
        return values.getFirst();
    }

    public void verifyBrowserPublication(AwsStorageConfig target,FileObject source,Publication copy) {
        var f=new FileObject();
        f.setStatus(AwsValues.FileStatus.AVAILABLE); f.setOrigin(AwsValues.FileOrigin.S3);
        f.setStorageConfigId(target.getId()); f.setObjectKey(source.getObjectKey());
        f.setPublishedObjectKey(copy.key()); f.setObjectVersionId(copy.version()); f.setEtag(copy.etag());
        signPublishedGet(target,f,Duration.ofMinutes(1));
    }

    public Identity headPublished(AwsStorageConfig c,FileObject f) {
        var location=published(c,f);
        var physical=new FileObject();
        physical.setObjectKey(location.key());
        try (var s3=clients.create(c)) { return head(s3,c,physical,location.version(),location.etag()); }
    }

    public record InventoryObject(String key,Instant modifiedAt,String etag,Long size) {
        public InventoryObject(String key,Instant modifiedAt) { this(key,modifiedAt,null,null); }
    }
    public record InventoryPage(List<InventoryObject> objects,String nextToken) {}

    /** Exactly one page, scoped to the current project's prefix and verified account. */
    public InventoryPage inventoryPage(AwsStorageConfig config,String root,String token) {
        try (var s3=clients.create(config)) {
            var page=s3.listObjectsV2(r->r.bucket(config.getBucket()).prefix(root+"/").maxKeys(32)
                    .continuationToken(token).expectedBucketOwner(config.getVerifiedAccountId()));
            return new InventoryPage(page.contents().stream().map(o->new InventoryObject(o.key(),o.lastModified(),o.eTag(),o.size())).toList(),
                    page.nextContinuationToken());
        }
    }

    /** Read the installed location without publishing a new snapshot for legacy rows. */
    public boolean recordedObjectExists(AwsStorageConfig config,FileObject file) {
        try (var s3=clients.create(config)) {
            var address=new FileObject();
            address.setObjectKey(file.readKey());
            String etag=file.getEtag();
            String condition=etag==null?null:"\""+unquote(etag)+"\"";
            var observed=head(s3,config,address,file.getObjectVersionId(),condition);
            if (observed!=null) {
                if (immutableVersion(file.getObjectVersionId()) && !Objects.equals(file.getObjectVersionId(),observed.version()))
                    throw new UnprovenVersion();
                if (etag==null || (observed.etag()!=null && unquote(etag).equals(unquote(observed.etag())))) return true;
                if (immutableVersion(file.getObjectVersionId())) throw new UnprovenVersion();
                return false;
            }
            // A missing bucket also returns 404. Only a reachable, owned bucket establishes file absence.
            s3.headBucket(r->r.bucket(config.getBucket()).expectedBucketOwner(config.getVerifiedAccountId()));
            return false;
        }
    }

    public void removePhysical(AwsStorageConfig c,String key,String version,String etag) {
        var file=new FileObject(); file.setObjectKey(key);
        try (var s3=clients.create(c)) {
            if (immutableVersion(version)) {
                var h=head(s3,c,file,version);
                if (h==null) { requireVersionGone(s3,c,key,version); return; }
                if (!version.equals(h.version()) || !Objects.equals(etag,h.etag())) throw new UnprovenVersion();
                removeExact(s3,c,file,version,etag);
                return;
            }
            // The null slot survives enabling versioning. Never hide it with a delete marker.
            var mode=s3.getBucketVersioning(r->r.bucket(c.getBucket()).expectedBucketOwner(c.getVerifiedAccountId()));
            if (mode.status()==BucketVersioningStatus.UNKNOWN_TO_SDK_VERSION) throw new UnprovenVersion();
            String slot=mode.status()==null ? null : "null";
            var h=head(s3,c,file,slot);
            if (h==null) { requireVersionGone(s3,c,key,"null"); return; }
            // A matching ETag can belong to a later PUT/COPY; null versions have no stable generation ID.
            if (etag==null || Objects.equals(h.etag(),etag)) throw new UnprovenVersion();
            if (slot==null && s3.getBucketVersioning(r->r.bucket(c.getBucket())
                    .expectedBucketOwner(c.getVerifiedAccountId())).status()!=null) throw new UnprovenVersion();
        }
    }

    /** Only an application-reserved key with an independent provider receipt is eligible. */
    public void removeControlled(AwsStorageConfig c,Generation generation) {
        var file=new FileObject(); file.setObjectKey(generation.key());
        try (var s3=clients.create(c)) {
            ReservedPrefixPolicy.require(s3,c,generation.key());
            abortRemaining(s3,c,file);
            var mode=s3.getBucketVersioning(r->r.bucket(c.getBucket()).expectedBucketOwner(c.getVerifiedAccountId()));
            if (mode.status()!=null) throw new UnprovenVersion();
            var observed=head(s3,c,file,null);
            if (observed==null) { requireVersionGone(s3,c,generation.key(),"null"); return; }
            if (immutableVersion(observed.version()) || !generation.etag().equals(observed.etag())
                    || !generation.nonce().equals(observed.metadata().get(generation.metadataName()))
                    || generation.modifiedAt()==null || !generation.modifiedAt().equals(observed.modifiedAt()))
                throw new UnprovenVersion();
            if (s3.getBucketVersioning(r->r.bucket(c.getBucket()).expectedBucketOwner(c.getVerifiedAccountId())).status()!=null)
                throw new UnprovenVersion();
            removeExact(s3,c,file,"null",generation.etag());
        }
    }

    private static void removeExact(S3Client s3,AwsStorageConfig c,FileObject f,String version,String etag) {
        try {
            s3.deleteObject(r->{
                r.bucket(c.getBucket()).key(f.getObjectKey()).versionId(version).expectedBucketOwner(c.getVerifiedAccountId());
                if (!immutableVersion(version)) r.ifMatch(etag);
            });
        } catch (S3Exception failure) {
            if (failure.statusCode()!=404 && failure.statusCode()!=412) throw failure;
        }
        requireVersionGone(s3,c,f.getObjectKey(),version);
    }

    /** A current delete marker is not proof that a historical version disappeared. */
    private static void requireVersionGone(S3Client s3,AwsStorageConfig c,String key,String version) {
        for (var page:s3.listObjectVersionsPaginator(r->r.bucket(c.getBucket()).prefix(key).expectedBucketOwner(c.getVerifiedAccountId()))) {
            if (page.versions().stream().anyMatch(v->key.equals(v.key()) && (version==null || version.equals(v.versionId())))
                    || page.deleteMarkers().stream().anyMatch(m->key.equals(m.key()) && (version==null || version.equals(m.versionId()))))
                throw new UnprovenVersion();
        }
    }

    public void removePlanned(AwsStorageConfig c,FileObject f,String key,String version,String etag,String sourceEtag) {
        var file=new FileObject(); file.setObjectKey(key);
        try (var s3=clients.create(c)) {
            abortRemaining(s3,c,file);
            if (etag==null) {
                var h=head(s3,c,file,version);
                if (h!=null) throw new UnprovenVersion();
                requireVersionGone(s3,c,key,null);
                return;
            }
        }
        removePhysical(c,key,version,etag);
    }

    public void purgePublished(long fileId,long batch,String worker) { locations.purge(this,fileId,batch,worker); }

    public void purgePublished(long fileId,long batch,String worker,java.util.function.Consumer<com.fasterxml.jackson.databind.JsonNode> pin,Runnable fence) {
        locations.purge(this,fileId,batch,worker,pin,fence);
    }

    private static void requirePublished(AwsStorageConfig c,FileObject f) {
        if (f.getStatus()!=AwsValues.FileStatus.AVAILABLE || f.getOrigin()!=AwsValues.FileOrigin.S3
                || !Objects.equals(c.getId(),f.getStorageConfigId())) throw com.ruoyi.aws.service.StorageFailure.metadataConflict();
    }

    public Identity head(AwsStorageConfig c,FileObject f,String version) {
        if (f.getStatus()==AwsValues.FileStatus.AVAILABLE) return headPublished(c,f);
        try (var s3 = clients.create(c)) { return head(s3,c,f,version); }
    }
    private static Identity head(S3Client s3,AwsStorageConfig c,FileObject f,String version) {
        return head(s3,c,f,version,null);
    }
    private static Identity head(S3Client s3,AwsStorageConfig c,FileObject f,String version,String expectedEtag) {
        try {
            var h = s3.headObject(r->r.bucket(c.getBucket()).key(f.getObjectKey()).versionId(version).ifMatch(expectedEtag)
                    .expectedBucketOwner(c.getVerifiedAccountId()).checksumMode(ChecksumMode.ENABLED));
            String digest = h.checksumType()==ChecksumType.FULL_OBJECT && h.checksumSHA256()!=null
                    ? HexFormat.of().formatHex(Base64.getDecoder().decode(h.checksumSHA256())) : null;
            return new Identity(h.versionId(),h.eTag(),h.contentLength(),h.contentType(),h.metadata(),digest,h.lastModified());
        } catch (S3Exception e) {
            if (e.statusCode()==404) return null;
            if (e.statusCode()==405 && version!=null) throw new UnprovenVersion();
            throw e;
        }
    }
    static String unquote(String value) {
        return value.length()>=2 && value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1,value.length()-1) : value;
    }
}
