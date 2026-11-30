package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper.ProbePrefix;
import com.ruoyi.aws.storage.S3ClientFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import java.util.List;
import java.util.concurrent.Semaphore;

@Component
class StorageConnectionCheck {
    record Outcome(String message, String accountId) {
        boolean success() { return message.equals("REACHABLE_READ_ONLY") || message.equals("CAPABILITY_VERIFIED") || message.equals("CLEANUP_SUCCEEDED"); }
    }
    private final S3ClientFactory clients;
    private final StorageProbeVerifier probes;
    private final Semaphore slots = new Semaphore(16);

    StorageConnectionCheck(S3ClientFactory clients, StorageProbeVerifier probes) {
        this.clients = clients;
        this.probes = probes;
    }

    Outcome test(AwsStorageConfig row, StorageProbeVerifier.Deadline deadline) {
        if (!slots.tryAcquire()) throw StorageFailure.unavailable();
        try (var s3 = clients.create(row)) {
            StorageProbeCalls.headBucket(s3,row,deadline);
            String account = clients.accountId(row,deadline.call());
            if (row.getVerifiedAccountId() != null && !row.getVerifiedAccountId().equals(account))
                return new Outcome("CONFIGURATION_ERROR", null);
            probes.preflight(s3,row,account,deadline);
            return new Outcome("REACHABLE_READ_ONLY", account);
        } catch (DataAccessException | TransactionException outage) {
            throw outage;
        } catch (RuntimeException failure) {
            return new Outcome(StorageDependencyErrors.classify(failure),null);
        } finally {
            slots.release();
        }
    }

    Outcome verify(AwsStorageConfig previous, AwsStorageConfig candidate, String proof, String operation,
                   String proposedRoot, StorageProbeVerifier.Deadline deadline) {
        return verify(previous,candidate,proof,operation,proposedRoot,null,deadline);
    }

    Outcome verify(AwsStorageConfig previous, AwsStorageConfig candidate, String proof, String operation,
                   String proposedRoot, List<ProbePrefix> scope,
                   StorageProbeVerifier.Deadline deadline) {
        if (!slots.tryAcquire()) throw StorageFailure.unavailable();
        try (var s3 = clients.create(candidate)) {
            StorageProbeCalls.headBucket(s3,candidate,deadline);
            var progress = probes.store.progress(previous,proof);
            String original = progress == null ? previous.getVerifiedAccountId() : progress.account();
            if (original == null) original = clients.accountId(previous,deadline.call());
            String account = clients.accountId(candidate,deadline.call());
            if (!account.equals(original)) return new Outcome("ACCOUNT_MISMATCH",null);
            var capabilityProgress = progress != null && progress.accountOnly() ? null : progress;
            probes.verify(s3,candidate,account,proof,operation,proposedRoot,scope,capabilityProgress,deadline);
            return new Outcome("CAPABILITY_VERIFIED",account);
        } catch (DataAccessException | TransactionException outage) {
            throw outage;
        } catch (RuntimeException failure) {
            return new Outcome(StorageDependencyErrors.classify(failure),null);
        } finally {
            slots.release();
        }
    }

    Outcome recover(AwsStorageConfig observed, AwsStorageConfig candidate, String proof, StorageProbeVerifier.Deadline deadline) {
        if (!slots.tryAcquire()) throw StorageFailure.unavailable();
        try {
            var lease = probes.store.claim(observed,proof,candidate != null);
            try {
                // Only credentials may come from the candidate. Always use the freshly fenced routing snapshot.
                var row = lease.row;
                if (candidate != null) {
                    row.setAccessKeyCiphertext(candidate.getAccessKeyCiphertext());
                    row.setSecretKeyCiphertext(candidate.getSecretKeyCiphertext());
                }
                String account = clients.accountId(row,deadline.call());
                if (!account.equals(lease.data.account)) throw StorageFailure.conflict();
                try (var s3 = clients.create(row)) {
                    // An independently authorized replacement may clean the old key but cannot inherit its checks.
                    boolean restart = candidate != null && !java.util.Objects.equals(lease.data.proof,proof);
                    if (!probes.recover(s3,lease,restart,deadline)) return new Outcome("CLEANUP_TOMBSTONE",null);
                }
                return new Outcome("CLEANUP_SUCCEEDED",account);
            } catch (RuntimeException failed) {
                lease.release();
                throw failed;
            }
        } catch (DataAccessException | TransactionException outage) {
            throw outage;
        } catch (RuntimeException failure) {
            return new Outcome("CLEANUP_" + StorageDependencyErrors.classify(failure),null);
        } finally {
            slots.release();
        }
    }

    boolean ready(AwsStorageConfig row,String proof) {
        var progress = probes.store.progress(row,proof);
        return progress != null && !progress.accountOnly() && progress.done();
    }

    void consume(AwsStorageConfig row,String proof) { probes.store.consume(row,proof); }
}
