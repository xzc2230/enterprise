package com.ruoyi.aws.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.mapper.StorageProbeMapper;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Component
class ProbeJournalStore {
    static final long LEASE_MS = 90_000;
    // Exceeds the 45s invocation deadline, 90s lease and 30s skew allowance.
    static final long WINDOW_MS = 180_000;
    static final String PENDING = "CLEANUP_PENDING";
    static final String TOMBSTONE = "CLEANUP_TOMBSTONE";

    static class Entry {
        public Long projectId;
        public String root, nonce, key, month, acknowledgedVersion;
        public List<String> versions = List.of(), deleteMarkers = List.of();
        public boolean verified, exactDirectory, multipartIntent, multipartClosed, versionDeleteAcknowledged;
        public String probeUploadId, acknowledgedEtag, recoveredVersion, recoveredEtag;
        public boolean manualReview;
    }

    static class Journal {
        public long configId, configVersion, createdAt, expiresAt, reconcileUntil, revision;
        public String nonce, owner, requestId, actor, destinationFingerprint, state, account, proof, operation;
        // Preserve the identity of the authorized replacement before its first delete or completed empty scan.
        public String recoveryActor;
        public long cursor, initialCursor;
        public int scanIndex;
        public boolean scanningFinal;
        public boolean finalPage, pageVerified;
        public List<Entry> entries = new ArrayList<>();
        public List<Long> scopeProjects = List.of();
    }

    record Progress(long configVersion, String destinationFingerprint, String proof, String operation,
                    String actor, String account, long cursor, boolean done) {
        boolean accountOnly() { return "RECOVERED_ACCOUNT".equals(operation); }
    }

    private record ReadPoint(long configId,long generation,long actor,String fingerprint,String account,String nonce,long cursor) {}

    final class ReadCursor {
        private final AwsStorageConfig row;
        private final long actor = LoginUser.required().userId();
        private final String path = "$.users.\"" + actor + "\"";
        private final String account, nonce = UUID.randomUUID().toString();
        private String expected;
        long after;

        ReadCursor(AwsStorageConfig row,String account) {
            this.row = row;
            this.account = account;
            expected = mapper.readCheckpoint(row.getId(),path);
            if (expected != null) {
                var point = decode(expected,ReadPoint.class);
                if (point.configId() == row.getId() && point.generation() == row.getConfigVersion()
                        && point.actor() == actor && Objects.equals(point.fingerprint(),row.getDestinationFingerprint())
                        && Objects.equals(point.account(),account)) after = point.cursor();
            }
        }

        void advance(long id) {
            replaceCheckpoint(encode(new ReadPoint(row.getId(),row.getConfigVersion(),actor,
                    row.getDestinationFingerprint(),account,nonce,id)));
            after = id;
        }

        void finish() {
            if (expected != null) replaceCheckpoint(null);
        }

        private void replaceCheckpoint(String next) {
            if (mapper.advanceRead(row.getId(),row.getConfigVersion(),row.getDestinationFingerprint(),path,expected,next) != 1)
                throw StorageFailure.conflict();
            expected = next;
        }
    }

    ReadCursor readCursor(AwsStorageConfig row,String account) { return new ReadCursor(row,account); }

    final class Lease {
        final AwsStorageConfig row;
        final Journal data;
        private String expected;

        Lease(AwsStorageConfig row, Journal data) {
            this.row = row;
            this.data = data;
            expected = row.getProbeCleanup();
        }

        void authorizeDirectory() {
            if (!CleanupProbeScope.historical(data.operation)) return;
            tx.executeWithoutResult(status->{
                configs.selectByIdForUpdate(row.getId());
                requireJournalScope(row.getId(),data);
            });
        }

        void save(boolean live) {
            data.revision++;
            String next = encode(data);
            replace(row,expected,live,next,row.getProbeProgress(),data.state);
            expected = next;
        }

        void handoff(Entry entry) {
            String priorExpected=expected,priorActor=data.recoveryActor;
            long revision=data.revision;
            try {
                tx.executeWithoutResult(status->{
                    discardPriorCapability(true);
                    entry.manualReview=true;
                    var evidence=json.createObjectNode().put("bucket",row.getBucket()).put("region",row.getRegion())
                            .put("endpoint",row.getEndpoint()).put("pathStyle",Boolean.TRUE.equals(row.getPathStyleAccess()));
                    evidence.set("journal",json.valueToTree(data));
                    mapper.archiveProbe(row.getId(),data.nonce,entry.nonce,data.actor,evidence.toString());
                    save(true);
                });
            } catch (RuntimeException failed) {
                entry.manualReview=false;
                expected=priorExpected;
                data.recoveryActor=priorActor;
                data.revision=revision;
                throw failed;
            }
        }

        void release() {
            data.expiresAt = 0;
            save(true);
        }

        void tombstone() {
            if (!TOMBSTONE.equals(data.state)) data.reconcileUntil = now() + WINDOW_MS;
            data.state = TOMBSTONE;
            release();
        }

        void cancelEmpty() {
            if (!data.entries.isEmpty()) throw StorageFailure.conflict();
            replace(row,expected,true,null,row.getProbeProgress(),"CAPABILITY_FAILED");
        }

        void discardPriorCapability(boolean replacement) {
            if (replacement) data.recoveryActor = "user:" + LoginUser.required().userId();
        }

        void finish() {
            String progress = row.getProbeProgress();
            if (data.recoveryActor != null) {
                // The journal's independently confirmed account survives revoked original credentials.
                // A replacement starts with zero verified roots and must pass every rotation capability check.
                progress = encode(new Progress(data.configVersion,data.destinationFingerprint,null,
                        "RECOVERED_ACCOUNT",data.recoveryActor,data.account,0,false));
            } else if (data.pageVerified || data.cursor > data.initialCursor) {
                progress = encode(new Progress(data.configVersion,data.destinationFingerprint,data.proof,data.operation,
                        data.actor,data.account,data.cursor,data.pageVerified && data.finalPage));
            }
            replace(row,expected,true,null,progress,"CLEANUP_SUCCEEDED");
        }
    }

    private final AwsStorageConfigMapper configs;
    private final StorageProbeMapper mapper;
    private final TransactionTemplate tx;
    private final ObjectMapper json;

    ProbeJournalStore(AwsStorageConfigMapper configs, StorageProbeMapper mapper, TransactionTemplate tx, ObjectMapper json) {
        this.configs = configs;
        this.mapper = mapper;
        this.tx = new TransactionTemplate(tx.getTransactionManager());
        this.tx.setTimeout(5);
        this.json = json;
    }

    long now() { return mapper.nowMillis(); }

    Progress progress(AwsStorageConfig row, String proof) {
        if (row.getProbeProgress() == null) return null;
        var progress = decode(row.getProbeProgress(), Progress.class);
        boolean sameRoute = Objects.equals(progress.destinationFingerprint(),row.getDestinationFingerprint());
        // This receipt carries identity only: every capability check still starts at root zero for today's generation.
        if (progress.accountOnly() && sameRoute) return progress;
        if (progress.configVersion() != row.getConfigVersion() || !sameRoute) {
            if (row.getProbeCleanup() == null) replace(row,null,false,null,null,"VERIFICATION_INVALIDATED");
            throw StorageFailure.conflict();
        }
        if (!Objects.equals(proof,progress.proof())) {
            // A directory can leave the outstanding set between pages. A completed binding receipt
            // also belongs to one project root and must not block verification of another root.
            if (row.getProbeCleanup()==null && (CleanupProbeScope.historical(progress.operation())
                    || ("BIND".equals(progress.operation()) && progress.done()))) {
                replace(row,null,false,null,null,"VERIFICATION_INVALIDATED");
                throw StorageFailure.continuation();
            }
            throw StorageFailure.conflict();
        }
        return progress;
    }

    void consume(AwsStorageConfig row,String proof) {
        var receipt = progress(row,proof);
        if (receipt == null || receipt.accountOnly() || !receipt.done() || row.getProbeCleanup() != null) throw StorageFailure.conflict();
        replace(row,null,false,null,null,"CAPABILITY_VERIFIED");
    }

    Lease begin(AwsStorageConfig snapshot, String account, String proof, String operation, long cursor, boolean finalPage,List<AwsStorageConfigMapper.ProbePrefix> scope) {
        return tx.execute(status -> {
            var row = locked(snapshot);
            if (row.isMigrating() || row.getProbeCleanup() != null) throw StorageFailure.conflict();
            if (scope!=null && !scope.equals(CleanupProbeScope.read(configs,row.getId()))) throw StorageFailure.conflict();
            var d = new Journal();
            if (scope!=null) d.scopeProjects=scope.stream().map(AwsStorageConfigMapper.ProbePrefix::projectId).distinct().toList();
            d.nonce = UUID.randomUUID().toString();
            d.owner = UUID.randomUUID().toString();
            d.configId = row.getId();
            d.configVersion = row.getConfigVersion();
            d.destinationFingerprint = row.getDestinationFingerprint();
            d.state = PENDING;
            d.createdAt = now();
            d.expiresAt = d.createdAt + LEASE_MS;
            d.actor = "user:" + LoginUser.required().userId();
            d.requestId = Objects.toString(MDC.get("requestId"),d.owner);
            d.account = account;
            d.proof = proof;
            d.operation = operation;
            d.initialCursor = cursor;
            d.cursor = cursor;
            d.finalPage = finalPage;
            var lease = new Lease(row,d);
            lease.save(false);
            return lease;
        });
    }

    Lease claim(AwsStorageConfig observed, String proof, boolean replacement) {
        return tx.execute(status -> {
            var row = locked(observed);
            if (row.getProbeCleanup() == null) throw StorageFailure.conflict();
            var d = decode(row.getProbeCleanup(),Journal.class);
            requireJournalScope(row.getId(),d);
            long now = now();
            if (d.configId != row.getId() || d.configVersion != row.getConfigVersion()
                    || !Objects.equals(d.destinationFingerprint,row.getDestinationFingerprint()) || d.expiresAt > now
                    || (!replacement && proof != null && d.proof != null && !proof.equals(d.proof))) throw StorageFailure.conflict();
            d.owner = UUID.randomUUID().toString();
            d.expiresAt = now + LEASE_MS;
            d.requestId = Objects.toString(MDC.get("requestId"),d.owner);
            var lease = new Lease(row,d);
            lease.save(false);
            return lease;
        });
    }

    private void requireJournalScope(long id,Journal data) {
        if (!CleanupProbeScope.historical(data.operation)) return;
        boolean legacy="ROTATE_CLEANUP".equals(data.operation);
        CleanupProbeScope.requireAuthority(configs,id,data.scopeProjects,legacy);
        if (legacy && !configs.legacyJournalWithinScope(id,LoginUser.required().userId())) throw StorageFailure.missing();
    }

    private AwsStorageConfig locked(AwsStorageConfig observed) {
        configs.selectByIdForUpdate(observed.getId());
        var row = configs.selectVisible(observed.getId(),LoginUser.required().userId(),true);
        if (row == null) throw StorageFailure.missing();
        // Both raw receipts come directly from the same MySQL JSON columns. Compare before making any client.
        if (!Objects.equals(row.getConfigVersion(),observed.getConfigVersion())
                || !Objects.equals(row.getDestinationFingerprint(),observed.getDestinationFingerprint())
                || !Objects.equals(row.getProbeCleanup(),observed.getProbeCleanup())
                || !Objects.equals(row.getProbeProgress(),observed.getProbeProgress())) throw StorageFailure.conflict();
        return row;
    }

    private void replace(AwsStorageConfig row,String expected,boolean live,String next,String progress,String summary) {
        if (mapper.replace(row.getId(),row.getConfigVersion(),row.getDestinationFingerprint(),expected,row.getProbeProgress(),
                live,next,progress,summary) != 1) throw StorageFailure.conflict();
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException invalid) { throw StorageFailure.conflict(); }
    }

    private <T> T decode(String value,Class<T> type) {
        try { return json.readValue(value,type); }
        catch (JsonProcessingException invalid) { throw StorageFailure.conflict(); }
    }
}
