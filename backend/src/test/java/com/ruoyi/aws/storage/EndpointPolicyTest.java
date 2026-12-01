package com.ruoyi.aws.storage;

import com.ruoyi.aws.service.StorageFailure;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.sun.net.httpserver.HttpServer;
import org.apache.http.conn.DnsResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class EndpointPolicyTest {
    private static final String CUSTOM = "https://objects.example.test/store";
    private static final String BUCKET = "example-bucket";
    private static final DnsResolver PUBLIC = host -> new InetAddress[]{InetAddress.getByName("93.184.216.34")};
    private final List<EndpointPolicy> policies = new ArrayList<>();

    private EndpointPolicy policy(String allowed, boolean local, DnsResolver resolver, String... profiles) {
        var env = new MockEnvironment();
        env.setActiveProfiles(profiles);
        var policy = new EndpointPolicy(allowed, local, env, resolver);
        policies.add(policy);
        return policy;
    }

    @AfterEach
    void closeResolvers() {
        policies.forEach(EndpointPolicy::close);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://objects.example.test/store", "https://other.example.test/store",
            "https://objects.example.test:8443/store", "https://objects.example.test/other",
            "https://objects.example.test/store?mode=write", "https://user@objects.example.test/store"})
    void deniesUnlistedOriginOrPath(String input) {
        var policy = policy(CUSTOM, false, PUBLIC);
        assertThatThrownBy(() -> policy.endpoint(input)).isInstanceOf(StorageFailure.class);
    }

    @Test
    void aBrowserPartUrlRequiresTheSameVirtualHostGrantAsServerRequests() {
        var env=new MockEnvironment();
        env.setActiveProfiles("local");
        var cipher=new AwsCredentialCipher("",env);
        var row=new AwsStorageConfig();
        row.setRegion("eu-west-1");
        row.setBucket(BUCKET);
        row.setEndpoint(CUSTOM);
        row.setPathStyleAccess(false);
        row.setAccessKeyCiphertext(cipher.encrypt("test"));
        row.setSecretKeyCiphertext(cipher.encrypt("test"));
        var file=new com.ruoyi.aws.domain.FileObject();
        file.setObjectKey("merchant/test/project/demo/objects/key");
        var factory=new S3ClientFactory(cipher,policy(CUSTOM,false,PUBLIC));
        try {
            assertThatThrownBy(()->new S3ObjectGateway(factory).sign(row,file,"upload",1,20))
                    .isInstanceOf(StorageFailure.class);
        } finally { factory.close(); }
    }

    @Test
    void requiresExactCustomAuthorityIncludingVirtualHostedBuckets() {
        var sdk = mock(SdkHttpClient.class);
        var policy = policy(CUSTOM, false, PUBLIC);
        var transport = policy.s3Transport(sdk, Region.EU_WEST_1, policy.endpoint(CUSTOM), BUCKET);
        transport.prepareRequest(request(CUSTOM + "/object"));
        transport.prepareRequest(request(CUSTOM + "/100%25-complete"));
        for (var url : new String[]{"https://example-bucket.objects.example.test/store/object",
                "https://objects.example.test/another/object", "https://objects.example.test/storehouse/object"}) {
            assertThatThrownBy(() -> transport.prepareRequest(request(url))).isInstanceOf(StorageFailure.class);
        }
        verify(sdk, times(2)).prepareRequest(any());
    }

    @Test
    void permitsOnlySdkRegionalHostsAndConfiguredBucketForDefaultTransport() {
        var sdk = mock(SdkHttpClient.class);
        var policy = policy("", false, PUBLIC);
        var s3 = policy.s3Transport(sdk, Region.EU_WEST_1, null, BUCKET);
        s3.prepareRequest(request("https://example-bucket.s3.eu-west-1.amazonaws.com/object"));
        s3.prepareRequest(request("https://s3.eu-west-1.amazonaws.com/" + BUCKET));
        for (var url : new String[]{"https://another-bucket.s3.eu-west-1.amazonaws.com/object",
                "https://s3.us-west-2.amazonaws.com/object", "https://s3.eu-west-1.amazonaws.com.example.test/object",
                "http://s3.eu-west-1.amazonaws.com/object", "https://s3.eu-west-1.amazonaws.com:8080/object"}) {
            assertThatThrownBy(() -> s3.prepareRequest(request(url))).isInstanceOf(StorageFailure.class);
        }
        var sts = policy.stsTransport(sdk, Region.EU_WEST_1);
        sts.prepareRequest(request("https://sts.eu-west-1.amazonaws.com/"));
        assertThatThrownBy(() -> sts.prepareRequest(request("https://objects.example.test/")))
                .isInstanceOf(StorageFailure.class);
        verify(sdk, times(3)).prepareRequest(any());
    }

    @Test
    void socketResolverChecksEveryAddressAgainAfterPreflight() throws Exception {
        var calls = new AtomicInteger();
        var policy = policy(CUSTOM, false, host -> calls.incrementAndGet() == 1 ? PUBLIC.resolve(host)
                : new InetAddress[]{PUBLIC.resolve(host)[0], InetAddress.getLoopbackAddress()});
        assertThat(policy.endpoint(CUSTOM)).isEqualTo(URI.create(CUSTOM));
        assertThatThrownBy(() -> policy.dnsResolver().resolve("objects.example.test"))
                .isInstanceOf(UnknownHostException.class);
        assertThat(calls).hasValue(2);
    }

    @Test
    void connectionTestPreservesDnsFailureForAnAuthorizedHost() {
        var policy = policy(CUSTOM, false, host -> { throw new UnknownHostException(); });
        var config = new AwsStorageConfig();
        config.setRegion("eu-west-1");
        config.setEndpoint(CUSTOM);
        var factory = new S3ClientFactory(null, policy);
        try {
            assertThatThrownBy(() -> factory.create(config)).isInstanceOf(SdkClientException.class)
                    .hasCauseInstanceOf(UnknownHostException.class);
        } finally {
            factory.close();
        }
        assertThatThrownBy(() -> policy.endpoint(CUSTOM)).isInstanceOfSatisfying(StorageFailure.class, failure -> {
            assertThat(failure.status().value()).isEqualTo(503);
            assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE");
        });
    }

    @Test
    void socketLookupHasABoundedDeadlineEvenWhenTheSystemResolverStalls() {
        var release = new CountDownLatch(1);
        var policy = policy(CUSTOM, false, host -> {
            try {
                release.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new UnknownHostException();
            }
            return PUBLIC.resolve(host);
        });
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(4), () ->
                    assertThatThrownBy(() -> policy.dnsResolver().resolve("objects.example.test"))
                            .isInstanceOf(UnknownHostException.class).hasCauseInstanceOf(SocketTimeoutException.class));
        } finally {
            release.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.0.0.0", "127.0.0.1", "10.0.0.1", "172.16.0.1", "192.168.1.1", "169.254.169.254",
            "100.100.100.200", "168.63.129.16", "224.0.0.1", "255.255.255.255", "::1", "fd00:ec2::254",
            "fe80::1", "ff02::1", "2002:7f00:1::", "64:ff9b::7f00:1"})
    void rejectsNonPublicAnswers(String ip) {
        var policy = policy(CUSTOM, false, host -> new InetAddress[]{InetAddress.getByName(ip)});
        assertThatThrownBy(() -> policy.endpoint(CUSTOM)).isInstanceOf(StorageFailure.class);
    }

    @Test
    void rejectsMappedIpv6PrivateAnswerRegardlessOfJavaRepresentation() throws Exception {
        byte[] bytes = new byte[16];
        bytes[10] = bytes[11] = (byte) 255;
        bytes[12] = 127;
        bytes[15] = 1;
        var mapped = Inet6Address.getByAddress(null, bytes, -1);
        var policy = policy(CUSTOM, false, host -> new InetAddress[]{mapped});
        assertThatThrownBy(() -> policy.endpoint(CUSTOM)).isInstanceOf(StorageFailure.class);
    }

    @Test
    void localExceptionsRequireExplicitIsolatedProfileAndSpecificEndpoint() {
        String local = "http://localhost:9000";
        DnsResolver loopback = host -> new InetAddress[]{InetAddress.getLoopbackAddress()};
        for (String[] profiles : new String[][]{{}, {"prod"}, {"local", "prod"}, {"test", "staging"}}) {
            assertThatThrownBy(() -> policy(local, true, loopback, profiles).endpoint(local))
                    .isInstanceOf(RuntimeException.class);
        }
        assertThatThrownBy(() -> policy(local, false, loopback, "test").endpoint(local))
                .isInstanceOf(RuntimeException.class);
        var policy = policy(local, true, loopback, "test");
        assertThat(policy.endpoint(local)).isEqualTo(URI.create(local));
        assertThatThrownBy(() -> policy.endpoint(local + "/extra")).isInstanceOf(StorageFailure.class);
        assertThatThrownBy(() -> policy.dnsResolver().resolve("sts.eu-west-1.amazonaws.com"))
                .isInstanceOf(UnknownHostException.class);
    }

    @Test
    void localServiceEndpointMayCarryStsOnlyOnItsExactApprovedOrigin() {
        String local = "http://localhost:9000";
        var sdk = mock(SdkHttpClient.class);
        var policy = policy(local, true, host -> new InetAddress[]{InetAddress.getLoopbackAddress()}, "local");
        var stsEndpoint = policy.stsEndpoint(policy.endpoint(local));
        assertThat(stsEndpoint).isEqualTo(URI.create(local));
        var sts = policy.stsTransport(sdk, Region.EU_WEST_1, stsEndpoint);
        sts.prepareRequest(request(local + "/"));
        assertThatThrownBy(() -> sts.prepareRequest(request("http://localhost:9001/")))
                .isInstanceOf(StorageFailure.class);
        verify(sdk).prepareRequest(any());
    }

    @Test
    void productionCustomS3EndpointNeverOverridesRegionalSts() {
        var sdk = mock(SdkHttpClient.class);
        var policy = policy(CUSTOM, false, PUBLIC, "prod");
        URI s3Endpoint = policy.endpoint(CUSTOM);
        assertThat(policy.stsEndpoint(s3Endpoint)).isNull();
        var sts = policy.stsTransport(sdk, Region.EU_WEST_1, policy.stsEndpoint(s3Endpoint));
        sts.prepareRequest(request("https://sts.eu-west-1.amazonaws.com/"));
        assertThatThrownBy(() -> sts.prepareRequest(request(CUSTOM)))
                .isInstanceOf(StorageFailure.class);
        verify(sdk).prepareRequest(any());
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 307})
    void sdkReturnsRedirectWithoutContactingAnotherApprovedOrigin(int redirect) throws Exception {
        var source = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var destination = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var firstOrigin = "http://127.0.0.1:" + source.getAddress().getPort();
        var secondOrigin = "http://127.0.0.1:" + destination.getAddress().getPort();
        var sourceRequests = new AtomicInteger();
        var destinationRequests = new AtomicInteger();
        source.createContext("/", exchange -> {
            try (exchange) {
                sourceRequests.incrementAndGet();
                exchange.getResponseHeaders().set("Location", secondOrigin + "/" + BUCKET);
                exchange.sendResponseHeaders(redirect, -1);
            }
        });
        destination.createContext("/", exchange -> {
            try (exchange) {
                destinationRequests.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
            }
        });
        source.start();
        destination.start();
        var env = new MockEnvironment();
        env.setActiveProfiles("local");
        var cipher = new AwsCredentialCipher("", env);
        var row = new AwsStorageConfig();
        row.setRegion("eu-west-1");
        row.setBucket(BUCKET);
        row.setEndpoint(firstOrigin);
        row.setPathStyleAccess(true);
        row.setAccessKeyCiphertext(cipher.encrypt("test-access"));
        row.setSecretKeyCiphertext(cipher.encrypt("test-secret"));
        var policy = policy(firstOrigin + "," + secondOrigin, true, InetAddress::getAllByName, "test");
        var factory = new S3ClientFactory(cipher, policy);
        try (var s3 = factory.create(row)) {
            assertThatThrownBy(() -> s3.headBucket(r -> r.bucket(BUCKET)))
                    .isInstanceOfSatisfying(S3Exception.class, error -> assertThat(error.statusCode()).isEqualTo(redirect));
            assertThat(sourceRequests).hasPositiveValue();
            assertThat(destinationRequests).hasValue(0);
        } finally {
            factory.close();
            source.stop(0);
            destination.stop(0);
        }
    }

    private static HttpExecuteRequest request(String uri) {
        return HttpExecuteRequest.builder().request(SdkHttpRequest.builder().uri(URI.create(uri))
                .method(SdkHttpMethod.GET).build()).build();
    }
}
