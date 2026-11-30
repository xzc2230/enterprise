package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.mapper.StorageProbeMapper;
import com.ruoyi.aws.mapper.StorageProbeMapper.Root;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Component
class StorageProbeVerifier {
    private static final String SHA256 = "S/USLzRFVMU73i67jNK349FgCtYxw4Wl18ziPHeFRZo=";
    private static final DateTimeFormatter OBJECT_MONTH = DateTimeFormatter.ofPattern("uuuu/MM", java.util.Locale.ROOT);
    private final AwsStorageConfigMapper configs;
    private final StorageProbeMapper journal;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    StorageProbeVerifier(AwsStorageConfigMapper configs, StorageProbeMapper journal, TransactionTemplate tx, ObjectMapper json) {
        this.configs = configs;
        this.journal = journal;
        this.tx = new TransactionTemplate(tx.getTransactionManager());
        this.tx.setTimeout(5);
        this.json = json;
    }

    static class Deadline {
        private final long end = System.nanoTime() + Duration.ofSeconds(45).toNanos();
        AwsRequestOverrideConfiguration call() {
            long remaining = end - System.nanoTime();
            if (remaining <= 0) throw ApiCallTimeoutException.create("Verification deadline exceeded");
            Duration limit = Duration.ofNanos(Math.min(remaining, Duration.ofSeconds(6).toNanos()));
            return AwsRequestOverrideConfiguration.builder().apiCallTimeout(limit).apiCallAttemptTimeout(limit).build();
        }
    }

    List<Root> roots(long id) {
        List<Root> roots = journal.roots(id);
        if (roots.size() > 32) throw StorageFailure.conflict();
        return roots;
    }

    void preflight(S3Client s3, AwsStorageConfig row, List<Root> roots, Deadline deadline) {
        String nonce = UUID.randomUUID().toString();
        for (var root : targets(roots)) {
            list(s3, row.getBucket(), key(root, nonce), deadline);
        }
    }

    /** Persist the exact write intent before PUT. Each transfer to the next root keeps the same owner fence. */
    void verify(S3Client s3, AwsStorageConfig row, String account, List<Root> bindings, List<Root> targets, Deadline deadline) {
        String owner = UUID.randomUUID().toString();
        String requestId = Objects.toString(MDC.get("requestId"), owner);
        for (var root : targets(targets)) {
            String nonce = UUID.randomUUID().toString();
            YearMonth month = YearMonth.now(ZoneOffset.UTC);
            String key = key(root, nonce, month);
            tx.executeWithoutResult(status -> {
                var user = LoginUser.required();
                configs.selectByIdForUpdate(row.getId());
                var visible = configs.selectVisible(row.getId(), user.userId(), true);
                if (visible == null) throw StorageFailure.missing();
                if (visible.isMigrating() || !bindings.equals(roots(row.getId()))) throw StorageFailure.conflict();
                require(journal.begin(row.getId(), row.getConfigVersion(), root, key, nonce, owner,
                        "user:" + user.userId(), requestId, account, month.toString()));
            });
            try {
                var existing = list(s3, row.getBucket(), key, deadline);
                if (existing.versions().stream().anyMatch(item -> key.equals(item.key()))
                        || existing.deleteMarkers().stream().anyMatch(item -> key.equals(item.key())))
                    throw StorageFailure.conflict();
            } catch (RuntimeException failure) {
                require(journal.finish(row.getId(), owner, "CAPABILITY_FAILED"));
                throw failure;
            }
            var put = PutObjectRequest.builder().bucket(row.getBucket()).key(key).checksumSHA256(SHA256)
                    .overrideConfiguration(deadline.call());
            if (row.getKmsKeyId() != null) put.serverSideEncryption(ServerSideEncryption.AWS_KMS).ssekmsKeyId(row.getKmsKeyId());
            // An ambiguous PUT can still be committing remotely. Its durable lease outlives the complete SDK call.
            var written = s3.putObject(put.build(), RequestBody.fromBytes(new byte[]{1}));
            String version = written.versionId();
            require(journal.acknowledge(row.getId(), owner, version == null ? "null" : version));
            RuntimeException headFailure = null;
            try {
                var head = s3.headObject(HeadObjectRequest.builder().bucket(row.getBucket()).key(key).versionId(version)
                        .checksumMode(ChecksumMode.ENABLED).overrideConfiguration(deadline.call()).build());
                if (!Long.valueOf(1).equals(head.contentLength()) || !SHA256.equals(head.checksumSHA256()))
                    throw new IllegalStateException("Probe integrity verification failed");
            } catch (RuntimeException failure) {
                headFailure = failure;
            }
            try {
                clean(s3, row, owner, key, deadline);
            } catch (RuntimeException cleanupFailure) {
                journal.release(row.getId(), owner);
                throw cleanupFailure;
            }
            if (headFailure != null) {
                require(journal.finish(row.getId(), owner, "CAPABILITY_FAILED"));
                throw headFailure;
            }
        }
        // The caller can attest the candidate only after its version-checked credential update commits.
        require(journal.finish(row.getId(), owner, "CLEANUP_SUCCEEDED"));
    }

    void recover(S3Client s3, AwsStorageConfig row, String candidateAccount, Deadline deadline) {
        String owner = UUID.randomUUID().toString();
        var pending = tx.execute(status -> {
            configs.selectByIdForUpdate(row.getId());
            if (configs.selectVisible(row.getId(), LoginUser.required().userId(), true) == null) throw StorageFailure.missing();
            require(journal.reclaim(row.getId(), owner, Objects.toString(MDC.get("requestId"), owner)));
            return journal.pending(row.getId());
        });
        if (pending == null || !UUID.fromString(pending.nonce()).toString().equals(pending.nonce())
                || !pending.key().equals(key(new Root(pending.projectId(), pending.root(), 0), pending.nonce(),
                        YearMonth.parse(pending.pathMonth()))))
            throw StorageFailure.conflict();
        try {
            if (candidateAccount != null && !candidateAccount.equals(pending.accountId())) throw StorageFailure.conflict();
            clean(s3, row, owner, pending.key(), deadline);
            require(journal.finish(row.getId(), owner, "CLEANUP_SUCCEEDED"));
        } catch (RuntimeException failure) {
            journal.release(row.getId(), owner);
            throw failure;
        }
    }

    private void clean(S3Client s3, AwsStorageConfig row, String owner, String key, Deadline deadline) {
        // Delete a bounded page, then list from the beginning. A fresh invocation continues from durable S3 state.
        for (int page = 0; page < 8; page++) {
            var listed = list(s3, row.getBucket(), key, deadline);
            var versions = listed.versions().stream().filter(v -> key.equals(v.key())).map(ObjectVersion::versionId).toList();
            var markers = listed.deleteMarkers().stream().filter(v -> key.equals(v.key())).map(DeleteMarkerEntry::versionId).toList();
            if (versions.isEmpty() && markers.isEmpty()) {
                if (Boolean.TRUE.equals(listed.isTruncated()) && listed.versions().isEmpty() && listed.deleteMarkers().isEmpty())
                    throw new IllegalStateException("Incomplete version inventory");
                return;
            }
            require(journal.observe(row.getId(), owner, json.valueToTree(versions).toString(), json.valueToTree(markers).toString()));
            for (var group : List.of(versions, markers)) {
                for (String version : group) {
                    if (version == null || version.isBlank()) throw new IllegalStateException("Missing version identifier");
                    s3.deleteObject(DeleteObjectRequest.builder().bucket(row.getBucket()).key(key).versionId(version)
                            .overrideConfiguration(deadline.call()).build());
                }
            }
        }
        throw ApiCallTimeoutException.create("Probe cleanup batch exhausted");
    }

    private static ListObjectVersionsResponse list(S3Client s3, String bucket, String key, Deadline deadline) {
        var result = s3.listObjectVersions(ListObjectVersionsRequest.builder().bucket(bucket).prefix(key).maxKeys(32)
                .overrideConfiguration(deadline.call()).build());
        if (result == null) throw new IllegalStateException("Version inventory unavailable");
        return result;
    }

    private static List<Root> targets(List<Root> roots) {
        return roots.isEmpty() ? List.of(new Root(null, "", 0)) : roots;
    }

    static String key(Root root, String nonce) {
        return key(root, nonce, YearMonth.now(ZoneOffset.UTC));
    }

    private static String key(Root root, String nonce, YearMonth month) {
        String prefix = root.prefix();
        if (prefix == null || (root.id() != null && prefix.isBlank()) || prefix.startsWith("/") || prefix.contains("\\")
                || prefix.chars().anyMatch(Character::isISOControl)
                || java.util.Arrays.stream(prefix.split("/")).anyMatch(part -> part.equals(".") || part.equals("..")))
            throw StorageFailure.invalid();
        // A probe-specific IAM exception must not pass verification for a normal project object.
        String key = prefix.isEmpty() ? ".file-center/credential-check/" + nonce
                : prefix + (prefix.endsWith("/") ? "" : "/") + "objects/" + month.format(OBJECT_MONTH) + "/" + nonce;
        if (key.getBytes(StandardCharsets.UTF_8).length > 1024) throw StorageFailure.invalid();
        return key;
    }

    private static void require(int changed) {
        if (changed != 1) throw StorageFailure.conflict();
    }
}
