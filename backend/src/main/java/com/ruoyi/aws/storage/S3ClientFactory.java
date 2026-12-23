package com.ruoyi.aws.storage;

import com.ruoyi.aws.domain.AwsStorageConfig;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.http.apache.ProxyConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.*;
import software.amazon.awssdk.services.sts.StsClient;
import java.net.URI;
import java.time.Duration;

@Component
public class S3ClientFactory {
    private final AwsCredentialCipher cipher;
    private final EndpointPolicy policy;
    private final SdkHttpClient transport;
    private final SdkHttpClient zipImportTransport;
    private final ClientOverrideConfiguration limits = ClientOverrideConfiguration.builder()
            .apiCallTimeout(Duration.ofSeconds(10)).apiCallAttemptTimeout(Duration.ofSeconds(6)).build();

    public S3ClientFactory(AwsCredentialCipher cipher, EndpointPolicy policy) {
        this.cipher = cipher;
        this.policy = policy;
        this.transport = transport(32);
        this.zipImportTransport = transport(ZipImportObjects.CONCURRENT_REQUESTS);
    }

    private SdkHttpClient transport(int connections) {
        return ApacheHttpClient.builder().maxConnections(connections).dnsResolver(policy.dnsResolver())
                .proxyConfiguration(ProxyConfiguration.builder().useSystemPropertyValues(false)
                        .useEnvironmentVariableValues(false).build())
                .connectionAcquisitionTimeout(Duration.ofSeconds(3)).connectionTimeout(Duration.ofSeconds(3))
                .socketTimeout(Duration.ofSeconds(6)).build();
    }

    private StaticCredentialsProvider credentials(AwsStorageConfig row) {
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(cipher.decrypt(row.getAccessKeyCiphertext()),
                cipher.decrypt(row.getSecretKeyCiphertext())));
    }

    /** Caller closes each lightweight client. The factory owns the bounded, shared HTTP connection pool. */
    public S3Client create(AwsStorageConfig row) {
        return create(row,transport);
    }

    S3Client createZipImport(AwsStorageConfig row) {
        return create(row,zipImportTransport);
    }

    private S3Client create(AwsStorageConfig row,SdkHttpClient http) {
        Region region = EndpointPolicy.region(row.getRegion());
        URI endpoint = policy.clientEndpoint(row.getEndpoint());
        var builder = S3Client.builder().httpClient(policy.s3Transport(http, region, endpoint, row.getBucket()))
                .overrideConfiguration(limits).crossRegionAccessEnabled(false)
                .credentialsProvider(credentials(row)).region(region)
                .forcePathStyle(Boolean.TRUE.equals(row.getPathStyleAccess()));
        if (endpoint != null) builder.endpointOverride(endpoint);
        return builder.build();
    }

    void checkPresignedDestination(AwsStorageConfig row, URI signed) {
        URI endpoint=row.getEndpoint()==null || row.getEndpoint().isBlank() ? null : EndpointPolicy.canonical(row.getEndpoint());
        if (!policy.s3Destination(EndpointPolicy.region(row.getRegion()),endpoint,row.getBucket()).test(signed))
            throw com.ruoyi.aws.service.StorageFailure.invalid();
        policy.checkAddress(signed);
    }

    software.amazon.awssdk.services.s3.presigner.S3Presigner presigner(AwsStorageConfig row) {
        Region region = EndpointPolicy.region(row.getRegion());
        URI endpoint = policy.clientEndpoint(row.getEndpoint());
        var builder = software.amazon.awssdk.services.s3.presigner.S3Presigner.builder()
                .region(region).credentialsProvider(credentials(row))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(Boolean.TRUE.equals(row.getPathStyleAccess())).build());
        if (endpoint != null) builder.endpointOverride(endpoint);
        return builder.build();
    }

    public software.amazon.awssdk.services.s3control.S3ControlClient batch(AwsStorageConfig row) {
        Region region = EndpointPolicy.region(row.getRegion());
        URI endpoint=policy.clientEndpoint(row.getEndpoint());
        if (endpoint!=null && (!endpoint.getRawPath().isEmpty() || !policy.s3Destination(region,null,null).test(endpoint)))
            throw new S3ObjectGateway.UnsupportedChecksum();
        return software.amazon.awssdk.services.s3control.S3ControlClient.builder()
                .httpClient(policy.batchTransport(transport,region,row.getVerifiedAccountId()))
                .region(region).credentialsProvider(credentials(row)).overrideConfiguration(limits).build();
    }

    void requireSharedS3Service(AwsStorageConfig source,AwsStorageConfig target) {
        URI from=policy.clientEndpoint(source.getEndpoint()),to=policy.clientEndpoint(target.getEndpoint());
        var sourceRegion=EndpointPolicy.region(source.getRegion());
        var targetRegion=EndpointPolicy.region(target.getRegion());
        boolean sourceNative=from==null || (from.getRawPath().isEmpty() && policy.s3Destination(sourceRegion,null,source.getBucket()).test(from));
        boolean targetNative=to==null || (to.getRawPath().isEmpty() && policy.s3Destination(targetRegion,null,target.getBucket()).test(to));
        if (sourceNative && targetNative && sourceRegion.metadata().partition().id().equals(targetRegion.metadata().partition().id())) return;
        if (!sourceNative && !targetNative && java.util.Objects.equals(from,to)) return;
        throw com.ruoyi.aws.service.StorageFailure.invalid();
    }

    public String accountId(AwsStorageConfig row, AwsRequestOverrideConfiguration deadline) {
        var identity=callerIdentity(row,deadline);
        if (identity.account()==null || !identity.account().matches("[0-9]{12}")) throw new IllegalStateException("Unverified account");
        return identity.account();
    }

    String callerPrincipal(AwsStorageConfig row) {
        var identity=callerIdentity(row,null);
        String partition=software.amazon.awssdk.regions.PartitionMetadata.of(EndpointPolicy.region(row.getRegion())).id();
        String account=row.getVerifiedAccountId();
        String arn=identity.arn();
        if (!IamPrincipal.matches(arn,partition,account,"user") || !account.equals(identity.account()))
            throw new S3ObjectGateway.UnprovenVersion();
        return arn;
    }

    public software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse callerIdentity(AwsStorageConfig row,AwsRequestOverrideConfiguration deadline) {
        Region region = EndpointPolicy.region(row.getRegion());
        URI endpoint = policy.stsEndpoint(policy.clientEndpoint(row.getEndpoint()));
        var builder = StsClient.builder().httpClient(policy.stsTransport(transport, region, endpoint))
                .overrideConfiguration(limits).region(region).credentialsProvider(credentials(row));
        if (endpoint != null) builder.endpointOverride(endpoint);
        try (var sts = builder.build()) {
            var request=software.amazon.awssdk.services.sts.model.GetCallerIdentityRequest.builder();
            if (deadline!=null) request.overrideConfiguration(deadline);
            return sts.getCallerIdentity(request.build());
        }
    }


    @PreDestroy
    public void close() {
        transport.close();
        zipImportTransport.close();
    }
}
