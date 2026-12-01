package com.ruoyi.aws.storage;

import com.ruoyi.aws.service.StorageFailure;
import jakarta.annotation.PreDestroy;
import org.apache.http.conn.DnsResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.http.ExecutableHttpRequest;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.http.HttpExecuteRequest;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.regions.PartitionMetadata;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.endpoints.S3EndpointProvider;
import software.amazon.awssdk.services.sts.endpoints.StsEndpointProvider;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Component
public final class EndpointPolicy {
    private static final Pattern ENCODED_BYTE = Pattern.compile("%([a-fA-F0-9]{2})");
    private static final Map<String, Region> REGIONS = Region.regions().stream()
            .filter(region -> !region.isGlobalRegion()).collect(Collectors.toUnmodifiableMap(Region::id, r -> r));
    private static final Set<String> AWS_SUFFIXES = REGIONS.values().stream()
            .map(r -> PartitionMetadata.of(r).dnsSuffix()).collect(Collectors.toUnmodifiableSet());
    private final Set<URI> allowed;
    private final Set<String> localHosts;
    private final BoundedDnsResolver lookup;

    @Autowired
    public EndpointPolicy(@Value("${aws.storage.allowed-endpoints:}") String endpoints,
                          @Value("${aws.storage.allow-local-endpoints:false}") boolean allowLocal, Environment env) {
        this(endpoints, allowLocal, env, InetAddress::getAllByName);
    }

    EndpointPolicy(String endpoints, boolean allowLocal, Environment env, DnsResolver lookup) {
        String[] profiles = env.getActiveProfiles();
        if (allowLocal && (profiles.length != 1 || !Set.of("local", "test").contains(profiles[0]))) {
            throw new IllegalArgumentException("Local storage endpoints require a single active local or test profile");
        }
        var exact = new HashSet<URI>();
        var local = new HashSet<String>();
        if (!endpoints.isBlank()) {
            for (String value : endpoints.split(",", -1)) {
                URI uri = canonical(value.strip());
                // The shared pool also serves AWS. Its official hostnames always require public DNS answers.
                boolean customLocal = allowLocal && AWS_SUFFIXES.stream().noneMatch(suffix ->
                        uri.getHost().equals(suffix) || uri.getHost().endsWith("." + suffix));
                if (!customLocal && !"https".equals(uri.getScheme())) throw StorageFailure.invalid();
                if (customLocal) local.add(uri.getHost());
                exact.add(uri);
            }
        }
        allowed = Set.copyOf(exact);
        localHosts = Set.copyOf(local);
        this.lookup = new BoundedDnsResolver(lookup);
    }

    public static Region region(String id) {
        Region region = id == null ? null : REGIONS.get(id);
        if (region == null) throw StorageFailure.invalid();
        return region;
    }

    public static URI canonical(String value) {
        try {
            URI uri = URI.create(value);
            String protocol = uri.getScheme();
            String host = uri.getHost();
            int port = uri.getPort();
            if (host == null || protocol == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || port > 65535 || port == 0 || host.contains("%")
                    || uri.getRawAuthority().endsWith(":")) throw StorageFailure.invalid();
            protocol = protocol.toLowerCase(Locale.ROOT);
            if (!Set.of("https", "http").contains(protocol)) throw StorageFailure.invalid();
            String path = uri.getRawPath().replaceFirst("/+$", "");
            if (!path.matches("(/[A-Za-z0-9._~-]+)*") || hasDotSegment(path)) throw StorageFailure.invalid();
            int defaultPort = protocol.equals("https") ? 443 : 80;
            return URI.create(protocol + "://" + host.toLowerCase(Locale.ROOT)
                    + (port < 0 || port == defaultPort ? "" : ":" + port) + path);
        } catch (IllegalArgumentException invalid) {
            throw StorageFailure.invalid();
        }
    }

    public URI endpoint(String value) {
        try {
            return clientEndpoint(value);
        } catch (SdkClientException unresolved) {
            throw StorageFailure.unavailable();
        }
    }

    URI clientEndpoint(String value) {
        if (value == null || value.isEmpty()) return null;
        URI uri = canonical(value);
        if (!allowed.contains(uri)) throw StorageFailure.invalid();
        checkAddress(uri);
        return uri;
    }

    void checkAddress(URI uri) {
        try {
            resolve(uri.getHost());
        } catch (DeniedAddress invalid) {
            throw StorageFailure.invalid();
        } catch (UnknownHostException unresolved) {
            throw SdkClientException.builder().message("Storage endpoint resolution failed").cause(unresolved).build();
        }
    }

    DnsResolver dnsResolver() {
        return this::resolve;
    }

    @PreDestroy
    void close() {
        lookup.close();
    }

    private InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] answers = lookup.resolve(host);
        boolean local = localHosts.contains(host.toLowerCase(Locale.ROOT));
        if (answers.length == 0) throw new UnknownHostException("No storage endpoint addresses");
        for (InetAddress address : answers) {
            if (!DestinationAddress.allowed(address, local)) throw new DeniedAddress();
        }
        // Apache connects to one of these exact addresses without doing another hostname lookup.
        return answers;
    }

    private static final class DeniedAddress extends UnknownHostException {
        DeniedAddress() { super("Unapproved storage address"); }
    }

    /** Apache wraps a denied socket address in an SDK transport exception. */
    public static boolean isDeniedAddress(Throwable cause) {
        return cause instanceof DeniedAddress;
    }

    SdkHttpClient s3Transport(SdkHttpClient shared, Region region, URI endpoint, String bucket) {
        return guarded(shared,s3Destination(region,endpoint,bucket));
    }

    Predicate<URI> s3Destination(Region region, URI endpoint, String bucket) {
        if (endpoint != null) {
            if (!allowed.contains(endpoint)) throw StorageFailure.invalid();
            Set<URI> permitted = new HashSet<>(Set.of(endpoint));
            if (bucket != null && bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")) {
                for (var candidate : allowed) {
                    if (candidate.getHost().equals(bucket + "." + endpoint.getHost())
                            && candidate.getScheme().equals(endpoint.getScheme()) && candidate.getPort() == endpoint.getPort()
                            && candidate.getRawPath().equals(endpoint.getRawPath())) permitted.add(candidate);
                }
            }
            return actual -> permitted.stream().anyMatch(base -> within(base, actual));
        }
        var hosts = new HashSet<String>();
        var provider = S3EndpointProvider.defaultProvider();
        for (boolean global : new boolean[]{false, true}) {
            String host = provider.resolveEndpoint(p -> p.region(region).useGlobalEndpoint(global))
                    .join().url().getHost();
            hosts.add(host);
            if (bucket != null) hosts.add(bucket + "." + host);
        }
        return uri -> awsOrigin(hosts, uri);
    }

    SdkHttpClient batchTransport(SdkHttpClient shared, Region region, String account) {
        if (account == null || !account.matches("[0-9]{12}")) throw StorageFailure.invalid();
        String host = account + ".s3-control." + region.id() + "." + PartitionMetadata.of(region).dnsSuffix();
        return guarded(shared, uri -> awsOrigin(Set.of(host),uri));
    }

    SdkHttpClient stsTransport(SdkHttpClient shared, Region region) {
        var hosts = new HashSet<String>();
        for (boolean global : new boolean[]{false, true}) {
            hosts.add(StsEndpointProvider.defaultProvider().resolveEndpoint(p -> p.region(region).useGlobalEndpoint(global))
                    .join().url().getHost());
        }
        return guarded(shared, uri -> awsOrigin(hosts, uri));
    }

    SdkHttpClient stsTransport(SdkHttpClient shared, Region region, URI serviceEndpoint) {
        return serviceEndpoint == null ? stsTransport(shared, region)
                : guarded(shared, uri -> within(serviceEndpoint, uri));
    }

    /** Only an explicitly enabled local/test service endpoint may multiplex STS. */
    URI stsEndpoint(URI s3Endpoint) {
        return s3Endpoint != null && localHosts.contains(s3Endpoint.getHost().toLowerCase(Locale.ROOT))
                ? s3Endpoint : null;
    }

    private static boolean awsOrigin(Set<String> hosts, URI uri) {
        return "https".equals(uri.getScheme()) && (uri.getPort() == -1 || uri.getPort() == 443)
                && hosts.contains(uri.getHost()) && uri.getRawUserInfo() == null;
    }

    private static boolean within(URI base, URI actual) {
        if (!base.getScheme().equals(actual.getScheme()) || !base.getHost().equalsIgnoreCase(actual.getHost())
                || effectivePort(base) != effectivePort(actual) || actual.getRawUserInfo() != null) return false;
        String prefix = base.getRawPath();
        if (prefix.isEmpty()) return true;
        String path = actual.getRawPath();
        return (path.equals(prefix) || path.startsWith(prefix + "/")) && safeBelowPrefix(actual.getPath());
    }

    private static boolean safeBelowPrefix(String path) {
        // A gateway may decode more than once. Preserve literal percent signs in ordinary object keys.
        while (!hasDotSegment(path) && path.indexOf('\\') < 0) {
            Matcher encoded = ENCODED_BYTE.matcher(path);
            if (!encoded.find()) return true;
            path = encoded.replaceAll(match -> Matcher.quoteReplacement(
                    Character.toString(Integer.parseInt(match.group(1), 16))));
        }
        return false;
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) return uri.getPort();
        return "https".equals(uri.getScheme()) ? 443 : 80;
    }

    private static boolean hasDotSegment(String path) {
        return Arrays.stream(path.split("/")).anyMatch(segment -> segment.equals(".") || segment.equals(".."));
    }

    private static SdkHttpClient guarded(SdkHttpClient shared, Predicate<URI> permitted) {
        return new SdkHttpClient() {
            @Override
            public ExecutableHttpRequest prepareRequest(HttpExecuteRequest request) {
                if (!permitted.test(request.httpRequest().getUri())) throw StorageFailure.invalid();
                return shared.prepareRequest(request);
            }

            @Override
            public void close() { /* The factory owns the shared pool. */ }
        };
    }
}
