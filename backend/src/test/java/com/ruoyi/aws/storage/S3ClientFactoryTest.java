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
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
        var factory = new S3ClientFactory(cipher);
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
            server.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans={true,false})
    void rotationDeletesOnlyItsProbeVersionEvenIfReadFails(boolean readable) throws Exception {
        var cipher = new AwsCredentialCipher(Base64.getEncoder().encodeToString(new SecureRandom().generateSeed(32)),
                new MockEnvironment());
        var row = new AwsStorageConfig();
        row.setAccessKeyCiphertext(cipher.encrypt(UUID.randomUUID().toString()));
        row.setSecretKeyCiphertext(cipher.encrypt(UUID.randomUUID().toString()));
        row.setRegion("us-east-1");
        row.setBucket("probe-bucket");
        row.setKmsKeyId("test-kms-key");
        row.setPathStyleAccess(true);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var methods = new CopyOnWriteArrayList<String>();
        var key = new AtomicReference<String>();
        var sameObject = new AtomicBoolean(true);
        var kms = new AtomicBoolean();
        server.createContext("/",exchange -> {
            String method = exchange.getRequestMethod();
            methods.add(method);
            String path = exchange.getRequestURI().getPath();
            switch (method) {
                case "PUT" -> {
                    key.set(path);
                    kms.set("test-kms-key".equals(exchange.getRequestHeaders().getFirst("x-amz-server-side-encryption-aws-kms-key-id")));
                    exchange.getRequestBody().readAllBytes();
                    exchange.getResponseHeaders().add("x-amz-version-id","probe-version");
                    exchange.sendResponseHeaders(200,-1);
                }
                case "GET", "DELETE" -> {
                    if (!path.equals(key.get()) || !"versionId=probe-version".equals(exchange.getRequestURI().getQuery()))
                        sameObject.set(false);
                    if (method.equals("GET") && readable) {
                        exchange.sendResponseHeaders(200,1);
                        exchange.getResponseBody().write(1);
                    } else exchange.sendResponseHeaders(method.equals("DELETE") ? 204 : 403,-1);
                }
                default -> exchange.sendResponseHeaders(200,-1);
            }
            exchange.close();
        });
        server.start();
        row.setEndpoint("http://127.0.0.1:"+server.getAddress().getPort());
        var factory = new S3ClientFactory(cipher);
        try {
            if (readable) factory.verifyReadWrite(row);
            else assertThatThrownBy(() -> factory.verifyReadWrite(row))
                    .isInstanceOf(software.amazon.awssdk.services.s3.model.S3Exception.class);
            assertThat(methods).containsExactly("HEAD","PUT","GET","DELETE");
            assertThat(key.get()).startsWith("/probe-bucket/.file-center/credential-check/");
            assertThat(sameObject.get() && kms.get()).isTrue();
        } finally {
            factory.close();
            server.stop(0);
        }
    }
}
