package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper.ProbePrefix;
import com.ruoyi.aws.mapper.StorageProbeMapper;
import com.ruoyi.aws.mapper.StorageProbeMapper.Root;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.awscore.AwsRequestOverrideConfiguration;
import software.amazon.awssdk.core.exception.ApiCallTimeoutException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

@Component
class StorageProbeVerifier {
    private static final int PAGE_SIZE = 32;
    private static final DateTimeFormatter OBJECT_MONTH = DateTimeFormatter.ofPattern("uuuu/MM", java.util.Locale.ROOT);
    private final StorageProbeMapper journal;
    final ProbeJournalStore store;

    StorageProbeVerifier(StorageProbeMapper journal, ProbeJournalStore store) {
        this.journal = journal;
        this.store = store;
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


    void preflight(S3Client s3, AwsStorageConfig row, String account, Deadline deadline) {
        if (row.getProbeCleanup() != null || "CLEANUP_PENDING".equals(row.getLastTestResult())
                || "CLEANUP_TOMBSTONE".equals(row.getLastTestResult())) {
            long after = 0;
            do {
                deadline.call();
                var page = journal.roots(row.getId(),after);
                var targets = page.subList(0,Math.min(PAGE_SIZE,page.size()));
                if (targets.isEmpty() && after == 0) targets = List.of(new Root(null,"",0));
                for (var root : targets) {
                    list(s3,row.getBucket(),key(root,UUID.randomUUID().toString()),account,deadline);
                    if (root.id() != null) after = root.id();
                }
                if (page.size() <= PAGE_SIZE) return;
            } while (true);
        }
        var cursor = store.readCursor(row,account);
        do {
            deadline.call();
            var page = journal.roots(row.getId(),cursor.after);
            var targets = page.subList(0,Math.min(PAGE_SIZE,page.size()));
            if (targets.isEmpty() && cursor.after == 0) targets = List.of(new Root(null,"",0));
            for (var root : targets) {
                list(s3,row.getBucket(),key(root,UUID.randomUUID().toString()),account,deadline);
                if (root.id() != null) cursor.advance(root.id());
            }
            if (page.size() <= PAGE_SIZE) {
                cursor.finish();
                return;
            }
        } while (true);
    }

    void verify(S3Client s3, AwsStorageConfig row, String account, String proof, String operation,
                String proposedRoot, List<ProbePrefix> scope,
                ProbeJournalStore.Progress progress, Deadline deadline) {
        if (progress != null && !account.equals(progress.account())) throw StorageFailure.conflict();
        if (progress != null && progress.done()) return;
        long cursor = progress == null ? 0 : progress.cursor();
        List<Root> page;
        if (scope != null) {
            if (cursor<0 || cursor>scope.size()) throw StorageFailure.conflict();
            page=java.util.stream.LongStream.range(cursor,Math.min(cursor+PAGE_SIZE+1,scope.size()))
                    .mapToObj(i->new Root(i+1,scope.get((int)i).prefix(),0)).toList();
        } else page=proposedRoot==null ? journal.roots(row.getId(),cursor) : List.of(new Root(null,proposedRoot,0));
        var targets = page.subList(0,Math.min(PAGE_SIZE,page.size()));
        if (targets.isEmpty()) targets = List.of(new Root(null,"",0));
        var lease = store.begin(row,account,proof,operation,cursor,page.size() <= PAGE_SIZE,scope);
        try {
            for (var root : targets) {
                var entry = new ProbeJournalStore.Entry();
                entry.projectId = scope == null || root.id()==null ? root.id() : Long.valueOf(scope.get(Math.toIntExact(root.id()-1)).projectId());
                entry.root = root.prefix();
                entry.nonce = UUID.randomUUID().toString();
                var month = YearMonth.now(ZoneOffset.UTC);
                entry.month = month.toString();
                entry.exactDirectory = scope != null && root.id()!=null && scope.get(Math.toIntExact(root.id()-1)).exactDirectory();
                entry.key = key(root,entry.nonce,month,entry.exactDirectory);
                lease.authorizeDirectory();
                var inventory = list(s3,row.getBucket(),entry.key,account,deadline);
                if (inventory.versions().stream().anyMatch(v->entry.key.equals(v.key()))
                        || inventory.deleteMarkers().stream().anyMatch(v->entry.key.equals(v.key())))
                    throw StorageFailure.conflict();
                lease.data.entries.add(entry);
                lease.save(true);
                if (entry.exactDirectory) CleanupProbeMultipart.verify(s3,lease,entry,deadline);
                // A paused/ambiguous write may outlive its lease. Recovery must retain this exact key.
                var written = scope!=null
                        ? StorageProbeCalls.putCleanupProbe(s3,row,entry.key,entry.nonce,account,deadline)
                        : StorageProbeCalls.put(s3,row,entry.key,deadline);
                entry.acknowledgedEtag=written.eTag();
                entry.acknowledgedVersion = written.versionId() == null ? "null" : written.versionId();
                lease.save(true);
                StorageProbeCalls.checkCurrent(s3,row,entry.key,written,deadline);
                clean(s3,lease,entry,false,false,deadline);
                if (scope!=null && !entry.versionDeleteAcknowledged) throw StorageFailure.conflict();
                entry.verified = true;
                if (root.id() != null) lease.data.cursor = root.id();
                lease.data.pageVerified = root.equals(targets.getLast());
                lease.save(true);
            }
            lease.tombstone();
        } catch (RuntimeException failure) {
            // For a failed attempt, recovery performs an independent inventory before starting its window.
            // Leave the durable intent untouched if a newer lease already took ownership.
            if (lease.data.entries.isEmpty()) lease.cancelEmpty();
            else if (!(failure instanceof StorageFailure)
                    && lease.data.entries.getLast().acknowledgedVersion != null) lease.release();
            throw failure;
        }
        throw StorageFailure.continuation();
    }

    boolean recover(S3Client s3, ProbeJournalStore.Lease lease, boolean discardPriorCapability, Deadline deadline) {
        for (var entry : lease.data.entries) {
            if (!UUID.fromString(entry.nonce).toString().equals(entry.nonce)
                    || !entry.key.equals(key(new Root(entry.projectId,entry.root,0),entry.nonce,YearMonth.parse(entry.month),entry.exactDirectory)))
                throw StorageFailure.conflict();
        }
        var data = lease.data;
        boolean finalScan = ProbeJournalStore.TOMBSTONE.equals(data.state) && store.now() >= data.reconcileUntil;
        if (data.scanningFinal != finalScan) {
            data.scanningFinal = finalScan;
            data.scanIndex = 0;
            lease.save(true);
        }
        while (data.scanIndex < data.entries.size()) {
            var entry = data.entries.get(data.scanIndex);
            lease.authorizeDirectory();
            if (clean(s3,lease,entry,discardPriorCapability,true,deadline) && finalScan) {
                lease.discardPriorCapability(discardPriorCapability);
                lease.tombstone();
                return false;
            }
            data.scanIndex++;
            lease.save(true);
        }
        lease.discardPriorCapability(discardPriorCapability);
        if (finalScan) {
            lease.finish();
            return true;
        }
        data.scanIndex = 0;
        lease.tombstone();
        return false;
    }

    private boolean clean(S3Client s3, ProbeJournalStore.Lease lease, ProbeJournalStore.Entry entry,
                          boolean discardPriorCapability, boolean recovering, Deadline deadline) {
        if (entry.manualReview) return false;
        boolean strict=CleanupProbeScope.OPERATION.equals(lease.data.operation) || ("ROTATE_CLEANUP_V2".equals(lease.data.operation) && entry.exactDirectory);
        boolean found = CleanupProbeMultipart.reconcile(s3,lease,entry,deadline);
        for (int page = 0; page < 8; page++) {
            lease.save(true);
            var listed = list(s3,lease.row.getBucket(),entry.key,lease.data.account,deadline);
            var versions = listed.versions().stream().filter(v -> entry.key.equals(v.key())).map(ObjectVersion::versionId).toList();
            var markers = listed.deleteMarkers().stream().filter(v -> entry.key.equals(v.key())).map(DeleteMarkerEntry::versionId).toList();
            if (versions.isEmpty() && markers.isEmpty()) {
                if (Boolean.TRUE.equals(listed.isTruncated()) && listed.versions().isEmpty() && listed.deleteMarkers().isEmpty())
                    throw new IllegalStateException("Incomplete version inventory");
                return found;
            }
            entry.versions = versions;
            entry.deleteMarkers = markers;
            String versionForCleanup=entry.acknowledgedVersion,etagForCleanup=entry.acknowledgedEtag;
            if (recovering && versionForCleanup==null && !strict) {
                // Older probes carry neither a PUT receipt nor a protected, authenticated null slot.
                lease.handoff(entry);
                return true;
            }
            if (strict && recovering && versionForCleanup==null) {
                lease.discardPriorCapability(true);
                entry.recoveredVersion=null;
                entry.recoveredEtag=null;
                if (markers.isEmpty() && versions.size()==1) {
                    String candidate=versions.getFirst();
                    var tag=StorageProbeCalls.recoverOrdinaryNullSlot(s3,lease.row,entry,candidate,lease.data.account,deadline);
                    if (tag!=null) {
                        entry.recoveredVersion=candidate;
                        entry.recoveredEtag=tag;
                        lease.save(true);
                    }
                }
                versionForCleanup=entry.recoveredVersion;
                etagForCleanup=entry.recoveredEtag;
            }
            if (strict && (!markers.isEmpty() || versions.size()!=1 || !versions.getFirst().equals(versionForCleanup))) {
                if (!recovering) throw StorageFailure.conflict();
                lease.handoff(entry);
                return true;
            }
            found = true;
            // A replacement's DELETE can succeed before this process observes the result.
            lease.discardPriorCapability(discardPriorCapability);
            if (ProbeJournalStore.TOMBSTONE.equals(lease.data.state)) {
                // Persist late-write evidence before DELETE can remove the only remote evidence.
                lease.data.reconcileUntil = store.now() + ProbeJournalStore.WINDOW_MS;
                if (lease.data.scanningFinal) {
                    lease.data.scanIndex = 0;
                    lease.data.scanningFinal = false;
                }
            }
            lease.save(true);
            for (var group : List.of(versions,markers)) {
                for (String version : group) {
                    if (version == null || version.isBlank()) throw new IllegalStateException("Missing version identifier");
                    var delete=DeleteObjectRequest.builder().bucket(lease.row.getBucket()).key(entry.key).versionId(version)
                            .expectedBucketOwner(lease.data.account).overrideConfiguration(deadline.call());
                    if (strict) {
                        try { StorageProbeCalls.checkVersion(s3,lease.row,entry,versionForCleanup,etagForCleanup,lease.data.account,deadline); }
                        catch (S3Exception changed) {
                            if (changed.statusCode()==404) continue;
                            if (!recovering || changed.statusCode()!=412) throw changed;
                            lease.handoff(entry); return true;
                        } catch (StorageFailure mismatched) {
                            if (!recovering || mismatched.status().value()!=409) throw mismatched;
                            lease.handoff(entry); return true;
                        }
                        // Immutable version IDs already pin the exact bytes. Some S3 deployments
                        // reject If-Match combined with versionId; null slots still need the fence.
                        if (!com.ruoyi.aws.storage.S3ObjectGateway.immutableVersion(version)) delete.ifMatch(etagForCleanup);
                    }
                    var removed=s3.deleteObject(delete.build());
                    if (strict) {
                        if (removed==null) throw StorageFailure.conflict();
                        if (!recovering) entry.versionDeleteAcknowledged=true;
                    }
                }
            }
        }
        throw ApiCallTimeoutException.create("Probe cleanup batch exhausted");
    }

    private static ListObjectVersionsResponse list(S3Client s3, String bucket, String key,String account, Deadline deadline) {
        var result = s3.listObjectVersions(ListObjectVersionsRequest.builder().bucket(bucket).prefix(key).maxKeys(32).expectedBucketOwner(account)
                .overrideConfiguration(deadline.call()).build());
        if (result == null) throw new IllegalStateException("Version inventory unavailable");
        return result;
    }

    static String key(Root root, String nonce) {
        return key(root, nonce, YearMonth.now(ZoneOffset.UTC),false);
    }

    private static String key(Root root, String nonce, YearMonth month,boolean exactDirectory) {
        String prefix = root.prefix();
        if (prefix == null || (!exactDirectory && root.id() != null && prefix.isBlank()) || prefix.startsWith("/") || prefix.contains("\\")
                || prefix.chars().anyMatch(Character::isISOControl)
                || java.util.Arrays.stream(prefix.split("/")).anyMatch(part -> part.equals(".") || part.equals("..")))
            throw StorageFailure.invalid();
        // A probe-specific IAM exception must not pass verification for a normal project object.
        if (exactDirectory && !prefix.isEmpty() && !prefix.endsWith("/")) throw StorageFailure.invalid();
        String key = exactDirectory ? prefix+nonce : prefix.isEmpty() ? ".file-center/credential-check/" + nonce
                : prefix + (prefix.endsWith("/") ? "" : "/") + "objects/" + month.format(OBJECT_MONTH) + "/" + nonce;
        if (key.getBytes(StandardCharsets.UTF_8).length > 1024) throw StorageFailure.invalid();
        return key;
    }

}
