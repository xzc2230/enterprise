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
    private final ClientOverrideConfiguration limits = ClientOverrideConfiguration.builder()
            .apiCallTimeout(Duration.ofSeconds(10)).apiCallAttemptTimeout(Duration.ofSeconds(6)).build();

    public S3ClientFactory(AwsCredentialCipher cipher, EndpointPolicy policy) {
        this.cipher = cipher;
        this.policy = policy;
        this.transport = ApacheHttpClient.builder().maxConnections(32).dnsResolver(policy.dnsResolver())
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
        Region region = EndpointPolicy.region(row.getRegion());
        URI endpoint = policy.clientEndpoint(row.getEndpoint());
        var builder = S3Client.builder().httpClient(policy.s3Transport(transport, region, endpoint, row.getBucket()))
                .overrideConfiguration(limits).crossRegionAccessEnabled(false)
                .credentialsProvider(credentials(row)).region(region)
                .forcePathStyle(Boolean.TRUE.equals(row.getPathStyleAccess()));
        if (endpoint != null) builder.endpointOverride(endpoint);
        return builder.build();
    }

    public String accountId(AwsStorageConfig row, AwsRequestOverrideConfiguration deadline) {
        Region region = EndpointPolicy.region(row.getRegion());
        try (var sts = StsClient.builder().httpClient(policy.stsTransport(transport, region)).overrideConfiguration(limits)
                .region(region).credentialsProvider(credentials(row)).build()) {
            String account = sts.getCallerIdentity(r -> r.overrideConfiguration(deadline)).account();
            if (account == null || !account.matches("[0-9]{12}")) throw new IllegalStateException("Unverified account");
            return account;
        }
    }


    @PreDestroy
    public void close() {
        transport.close();
    }
}
