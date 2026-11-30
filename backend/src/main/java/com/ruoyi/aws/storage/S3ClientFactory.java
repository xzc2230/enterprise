package com.ruoyi.aws.storage;

import com.ruoyi.aws.domain.AwsStorageConfig;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.*;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.sts.StsClient;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;

@Component
public class S3ClientFactory {
    private final AwsCredentialCipher cipher;
    private final SdkHttpClient transport = ApacheHttpClient.builder().maxConnections(32)
            .connectionAcquisitionTimeout(Duration.ofSeconds(3)).connectionTimeout(Duration.ofSeconds(3))
            .socketTimeout(Duration.ofSeconds(6)).build();
    private final ClientOverrideConfiguration limits = ClientOverrideConfiguration.builder()
            .apiCallTimeout(Duration.ofSeconds(10)).apiCallAttemptTimeout(Duration.ofSeconds(6)).build();

    public S3ClientFactory(AwsCredentialCipher cipher) {
        this.cipher = cipher;
    }

    private StaticCredentialsProvider credentials(AwsStorageConfig row) {
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(cipher.decrypt(row.getAccessKeyCiphertext()),
                cipher.decrypt(row.getSecretKeyCiphertext())));
    }

    /** Caller closes each lightweight client. The factory owns the bounded, shared HTTP connection pool. */
    public S3Client create(AwsStorageConfig row) {
        var builder = S3Client.builder().httpClient(transport).overrideConfiguration(limits)
                .credentialsProvider(credentials(row)).region(Region.of(row.getRegion()))
                .forcePathStyle(Boolean.TRUE.equals(row.getPathStyleAccess()));
        if (row.getEndpoint() != null) builder.endpointOverride(URI.create(row.getEndpoint()));
        return builder.build();
    }

    public String accountId(AwsStorageConfig row) {
        try (var sts = StsClient.builder().httpClient(transport).overrideConfiguration(limits)
                .region(Region.of(row.getRegion())).credentialsProvider(credentials(row)).build()) {
            String account = sts.getCallerIdentity(r -> {}).account();
            if (account == null || !account.matches("[0-9]{12}")) throw new IllegalStateException("Unverified account");
            return account;
        }
    }

    /** Rotation verifies object write and read access, including decryption under the configured KMS key. */
    public void verifyReadWrite(AwsStorageConfig row) {
        try (var s3 = create(row)) {
            String bucket = row.getBucket();
            s3.headBucket(r -> r.bucket(bucket));
            String object = ".file-center/credential-check/" + UUID.randomUUID();
            var put = PutObjectRequest.builder().bucket(bucket).key(object);
            if (row.getKmsKeyId() != null) {
                put.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(row.getKmsKeyId());
            }
            var written = s3.putObject(put.build(), RequestBody.fromBytes(new byte[]{1}));
            String version = written.versionId();
            try (var stream = s3.getObject(r -> r.bucket(bucket).key(object).versionId(version))) {
                if (stream.read() != 1) throw new IllegalStateException("Storage verification failed");
            } catch (java.io.IOException failure) {
                throw new IllegalStateException("Storage verification failed");
            } finally {
                s3.deleteObject(r -> r.bucket(bucket).key(object).versionId(version));
            }
        }
    }

    @PreDestroy
    public void close() {
        transport.close();
    }
}
