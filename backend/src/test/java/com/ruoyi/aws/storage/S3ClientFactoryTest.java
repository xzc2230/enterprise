package com.ruoyi.aws.storage;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.assertThat;

class S3ClientFactoryTest {
    @Test
    void signsForConfiguredRegionAndRoutesPathStyleAcrossClientCloses() throws Exception {
        String access = UUID.randomUUID().toString();
        var cipher = new AwsCredentialCipher(Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32)),
                new MockEnvironment());
        var row = new AwsStorageConfig();
        row.setAccessKeyCiphertext(cipher.encrypt(access));
        row.setSecretKeyCiphertext(cipher.encrypt(UUID.randomUUID().toString()));
        row.setRegion("eu-west-1");
        row.setPathStyleAccess(true);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0), 0);
        var valid = new AtomicBoolean();
        server.createContext("/", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            valid.set(exchange.getRequestMethod().equals("HEAD") && exchange.getRequestURI().getPath().startsWith("/test-bucket")
                    && auth != null && auth.contains("Credential=" + access + "/") && auth.contains("/eu-west-1/s3/aws4_request"));
            exchange.sendResponseHeaders(200,-1);
            exchange.close();
        });
        server.start();
        row.setEndpoint("http://127.0.0.1:"+server.getAddress().getPort());
        var env = new MockEnvironment();
        env.setActiveProfiles("test");
        var policy = new EndpointPolicy(row.getEndpoint(), true, env);
        var factory = new S3ClientFactory(cipher, policy);
        try {
            for (int i = 0; i < 2; i++) {
                valid.set(false);
                try (var client = factory.create(row)) {
                    client.headBucket(HeadBucketRequest.builder().bucket("test-bucket").build());
                }
                assertThat(valid.get()).isTrue();
            }
        } finally {
            factory.close();
            policy.close();
            server.stop(0);
        }
    }

}
