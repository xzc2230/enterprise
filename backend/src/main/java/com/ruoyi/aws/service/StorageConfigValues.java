package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.domain.AwsValues.Provider;
import com.ruoyi.aws.dto.StorageConfigRequest;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Objects;

final class StorageConfigValues {
    static void validate(StorageConfigRequest r, boolean create) {
        if (r == null || !text(r.name, 128) || !text(r.region, 64) || !r.region.matches("[a-z][a-z0-9-]*[a-z0-9]")) {
            throw StorageFailure.invalid();
        }
        if (!text(r.bucket, 63) || !r.bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")
                || r.bucket.contains("..") || r.bucket.matches("[0-9]+(\\.[0-9]+){3}")) {
            throw StorageFailure.invalid();
        }
        if (!create && (r.status == null || r.hasUnknownFields())) throw StorageFailure.invalid();
        if ((create && r.accessKey == null) || (r.accessKey == null) != (r.secretKey == null)
                || (r.accessKey != null && (!text(r.accessKey, 1024) || !text(r.secretKey, 4096)))) {
            throw StorageFailure.invalid();
        }
        if (r.kmsKeyId != null && !r.kmsKeyId.isEmpty() && !text(r.kmsKeyId, 512)) throw StorageFailure.invalid();
        if (r.endpoint != null && !r.endpoint.isEmpty()) endpoint(r.endpoint);
    }

    private static boolean text(String value, int max) {
        return value != null && !value.isBlank() && value.length() <= max && value.equals(value.strip())
                && value.chars().noneMatch(Character::isISOControl);
    }

    static void apply(AwsStorageConfig row, StorageConfigRequest r) {
        row.setName(r.name);
        row.setRegion(r.region);
        row.setBucket(r.bucket);
        row.setProvider(Provider.AWS_S3);
        row.setStatus(r.status == null ? EnabledStatus.ENABLED : r.status);
        row.setEndpoint(updatedEndpoint(row.getEndpoint(), r.endpoint));
        if (r.kmsKeyId != null) row.setKmsKeyId(r.kmsKeyId.isEmpty() ? null : r.kmsKeyId);
        if (r.pathStyleAccess != null || row.getPathStyleAccess() == null)
            row.setPathStyleAccess(Boolean.TRUE.equals(r.pathStyleAccess));
    }

    static boolean destinationChanged(AwsStorageConfig row, StorageConfigRequest r) {
        return !Objects.equals(row.getRegion(),r.region) || !Objects.equals(row.getBucket(),r.bucket)
                || !Objects.equals(row.getEndpoint(), updatedEndpoint(row.getEndpoint(), r.endpoint))
                || (r.pathStyleAccess != null && !Objects.equals(r.pathStyleAccess,row.getPathStyleAccess()))
                || (r.kmsKeyId != null && !Objects.equals(row.getKmsKeyId(),r.kmsKeyId.isEmpty() ? null : r.kmsKeyId));
    }

    private static String updatedEndpoint(String current, String input) {
        if (input == null) return current;
        String target = input.isEmpty() ? null : endpoint(input);
        if (current == null || target == null) return target;
        // Existing pins compare the exact stored bytes. An equivalent URI spelling is a no-op.
        try {
            return target.equals(endpoint(current)) ? current : target;
        } catch (StorageFailure invalidLegacyEndpoint) {
            return target;
        }
    }

    private static String endpoint(String value) {
        if (!text(value,1024)) throw StorageFailure.invalid();
        try {
            URI uri = new URI(value).normalize();
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!(scheme.equals("http") || scheme.equals("https")) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getPort() > 65535 || uri.getPort() == 0) throw StorageFailure.invalid();
            int port = uri.getPort();
            boolean defaultPort = scheme.equals("http") && port == 80 || scheme.equals("https") && port == 443;
            String path = uri.getRawPath().replaceFirst("/+$", "");
            return scheme + "://" + uri.getHost().toLowerCase(Locale.ROOT)
                    + (port < 0 || defaultPort ? "" : ":" + port) + path;
        } catch (URISyntaxException failure) {
            throw StorageFailure.invalid();
        }
    }
}
