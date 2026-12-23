package com.ruoyi.aws.storage;

import com.ruoyi.aws.domain.AwsStorageConfig;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketVersioningStatus;
import software.amazon.awssdk.services.s3.model.ChecksumMode;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.ServerSideEncryption;

@Component
public final class ZipImportObjects {
    public static final int CONCURRENT_REQUESTS = 128;
    private final S3ClientFactory clients;

    public ZipImportObjects(S3ClientFactory clients) { this.clients = clients; }

    public S3Client open(AwsStorageConfig config) { return clients.createZipImport(config); }

    public void checkWritePolicy(S3Client s3, AwsStorageConfig config, String objectKey, String snapshotKey) {
        var mode = s3.getBucketVersioning(r -> r.bucket(config.getBucket()).expectedBucketOwner(config.getVerifiedAccountId()));
        if (mode.status() == BucketVersioningStatus.UNKNOWN_TO_SDK_VERSION)
            throw new S3ObjectGateway.UnprovenVersion();
        if (mode.status() != BucketVersioningStatus.ENABLED) {
            ReservedPrefixPolicy.require(s3, config, objectKey);
            ReservedPrefixPolicy.require(s3, config, snapshotKey);
        }
    }

    public record Receipt(String version, String etag, Instant writtenAt) {
        public Receipt(String version, String etag) { this(version, etag, null); }
    }

    public void removeSource(AwsStorageConfig config, String key, String version, String etag, String job) {
        try (var s3 = clients.create(config)) {
            HeadObjectResponse source;
            try {
                source = s3.headObject(r -> r.bucket(config.getBucket()).key(key)
                        .expectedBucketOwner(config.getVerifiedAccountId()).versionId(version));
            } catch (S3Exception failure) {
                if (failure.statusCode() == 404) return;
                throw failure;
            }
            if (!job.equals(source.metadata().get("upload-session")) ||
                    (etag != null && (!etag.equals(source.eTag()) || !Objects.equals(version, source.versionId()))))
                throw new S3ObjectGateway.UnprovenVersion();
            if (!S3ObjectGateway.immutableVersion(source.versionId())) {
                ReservedPrefixPolicy.require(s3, config, key);
                var mode = s3.getBucketVersioning(r -> r.bucket(config.getBucket()).expectedBucketOwner(config.getVerifiedAccountId()));
                if (mode.status() != null && !"null".equals(source.versionId())) throw new S3ObjectGateway.UnprovenVersion();
            }
            s3.deleteObject(r -> {
                r.bucket(config.getBucket()).key(key).expectedBucketOwner(config.getVerifiedAccountId())
                        .versionId(source.versionId());
                if (!S3ObjectGateway.immutableVersion(source.versionId())) r.ifMatch(source.eTag());
            });
        }
    }

    public Receipt put(S3Client s3, AwsStorageConfig config, String key, String contentType, long length,
                       String sha, String job, Path content) {
        String checksum = Base64.getEncoder().encodeToString(HexFormat.of().parseHex(sha));
        var request = PutObjectRequest.builder().bucket(config.getBucket()).key(key)
                .expectedBucketOwner(config.getVerifiedAccountId()).contentType(contentType)
                .ifNoneMatch("*").checksumSHA256(checksum).metadata(Map.of("zip-import", job, "sha256", sha));
        if (config.getKmsKeyId() != null)
            request.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(config.getKmsKeyId());
        try {
            var written = s3.putObject(request.build(), RequestBody.fromFile(content));
            if (written.eTag() == null) throw new S3ObjectGateway.IntegrityFailure();
            if (S3ObjectGateway.immutableVersion(written.versionId()) && checksum.equals(written.checksumSHA256()))
                return new Receipt(written.versionId(), written.eTag());
            var actual = checked(s3, config, key, written.versionId(), written.eTag(), length, contentType, sha, job);
            return new Receipt(actual.versionId(), actual.eTag(), actual.lastModified());
        } catch (S3Exception existing) {
            if (existing.statusCode() != 412) throw existing;
            // A previous process may have sent this PUT and stopped before recording it.
            var head = head(s3, config, key, null, null);
            if (head == null) throw existing;
            if (!matches(head, checksum, length, contentType, job)) throw new S3ObjectGateway.NameExists();
            return new Receipt(head.versionId(), head.eTag());
        }
    }

    public void verify(S3Client s3, AwsStorageConfig config, String key, String version, String etag,
                       long length, String contentType, String sha, String job) {
        checked(s3, config, key, version, etag, length, contentType, sha, job);
    }

    private static HeadObjectResponse checked(S3Client s3, AwsStorageConfig config, String key, String version, String etag,
                                              long length, String contentType, String sha, String job) {
        String checksum = Base64.getEncoder().encodeToString(HexFormat.of().parseHex(sha));
        var head = head(s3, config, key, version, etag);
        if (head == null || !Objects.equals(version, head.versionId()) || !Objects.equals(etag, head.eTag()) ||
                !matches(head, checksum, length, contentType, job))
            throw new S3ObjectGateway.IntegrityFailure();
        return head;
    }

    private static boolean matches(HeadObjectResponse head, String checksum, long length, String type, String job) {
        return head.eTag() != null && head.contentLength() == length && checksum.equals(head.checksumSHA256()) &&
                type.equals(head.contentType()) && job.equals(head.metadata().get("zip-import"));
    }

    private static HeadObjectResponse head(S3Client s3, AwsStorageConfig config, String key, String version, String etag) {
        try {
            return s3.headObject(r -> r.bucket(config.getBucket()).key(key).expectedBucketOwner(config.getVerifiedAccountId())
                    .versionId(version).ifMatch(etag).checksumMode(ChecksumMode.ENABLED));
        } catch (S3Exception failure) {
            if (failure.statusCode() == 404) return null;
            throw failure;
        }
    }
}
