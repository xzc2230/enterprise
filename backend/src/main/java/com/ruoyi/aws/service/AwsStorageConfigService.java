package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.dto.*;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.storage.AwsCredentialCipher;
import com.ruoyi.aws.storage.EndpointPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

@Service
public class AwsStorageConfigService {
    private static final Logger audit = LoggerFactory.getLogger(AwsStorageConfigService.class);
    private final AwsStorageConfigMapper configs;
    private final AwsCredentialCipher cipher;
    private final StorageConnectionCheck checks;
    private final EndpointPolicy endpoints;
    private final TransactionTemplate tx;
    private final StorageConfigDataPurge purge;

    public AwsStorageConfigService(AwsStorageConfigMapper configs, AwsCredentialCipher cipher,
                                   StorageConnectionCheck checks, TransactionTemplate tx, EndpointPolicy endpoints,
                                   StorageConfigDataPurge purge) {
        this.configs = configs;
        this.cipher = cipher;
        this.checks = checks;
        this.endpoints = endpoints;
        this.tx = tx;
        this.purge = purge;
    }

    public record Page(List<StorageConfigResponse> items, long total) {}

    @Transactional(readOnly = true)
    public Page list(int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 200) throw StorageFailure.invalid();
        long user = LoginUser.required().userId();
        return new Page(configs.listVisible(user, (long)(page - 1) * pageSize, pageSize).stream()
                .map(StorageConfigResponse::from).toList(), configs.countVisible(user));
    }

    public StorageConfigResponse get(long id) { return StorageConfigResponse.from(visible(id,false)); }

    public StorageConfigResponse create(StorageConfigRequest request) {
        StorageConfigValues.validate(request,true);
        var row = new AwsStorageConfig();
        StorageConfigValues.apply(row, request);
        endpoints.endpoint(row.getEndpoint());
        row.setCreatedBy(actor());
        encryptPair(row, request);
        var result = tx.execute(status -> {
            configs.insert(row);
            return StorageConfigResponse.from(visible(row.getId(),true));
        });
        log(row.getId(),0L,"CREATE","OK");
        return result;
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public StorageConfigResponse update(long id, StorageConfigRequest request) {
        StorageConfigValues.validate(request,false);
        var snapshot = visible(id,true);
        boolean rotate = request.accessKey != null;
        var deadline = new StorageProbeVerifier.Deadline();
        boolean recoverCleanup = rotate && (Boolean.TRUE.equals(request.verifyCleanupAccess) || (!snapshot.isBound() && snapshot.isCleanupReferenced()));
        var scope = recoverCleanup ? tx.execute(status -> {
            configs.selectByIdForUpdate(id);
            return CleanupProbeScope.read(configs,id);
        }) : null;
        String operation = recoverCleanup ? CleanupProbeScope.OPERATION : "ROTATE";
        String scopeProof = scope == null ? "" : cipher.verificationProof(scope.stream()
                .map(p -> p.projectId()+":"+p.bindingVersion()+":"+(p.exactDirectory() ? "directory:" : "project:") + p.prefix()).toArray(String[]::new));
        String proof = rotate ? verificationProof(snapshot,operation,scopeProof,request.accessKey,request.secretKey) : null;
        if (rotate && StorageConfigValues.destinationChanged(snapshot,request)) throw StorageFailure.conflict();
        var candidate = new AwsStorageConfig();
        BeanUtils.copyProperties(snapshot,candidate);
        StorageConfigValues.apply(candidate,request);
        endpoints.endpoint(candidate.getEndpoint());
        if (rotate) encryptPair(candidate,request);
        if (rotate && pending(snapshot)) {
            continueRecovery(snapshot,candidate,proof,deadline);
            snapshot = sameDestination(snapshot);
            BeanUtils.copyProperties(snapshot,candidate,"accessKeyCiphertext","secretKeyCiphertext");
            StorageConfigValues.apply(candidate,request);
        }
        checkEdit(snapshot, request);
        String verifiedAccount = null;
        if (rotate) {
            var outcome = checks.verify(snapshot,candidate,proof,operation,null,scope,deadline);
            requireVerified(id,snapshot.getConfigVersion(),"ROTATE",outcome);
            verifiedAccount = outcome.accountId();
        }
        String account = verifiedAccount;
        long version = snapshot.getConfigVersion();
        var result = tx.execute(status -> {
            var row = locked(id, version);
            checkEdit(row,request);
            if (recoverCleanup && !scope.equals(CleanupProbeScope.read(configs,id))) throw StorageFailure.conflict();
            if (recoverCleanup) {
                if (!checks.ready(row,proof)) throw StorageFailure.conflict();
            } else if (rotate) checks.consume(row,proof);
            boolean routing = StorageConfigValues.destinationChanged(row,request);
            StorageConfigValues.apply(row,request);
            if (routing) {
                row.setLastTestTime(null);
                row.setLastTestResult(null);
            }
            if (rotate) {
                // Historical rows with no recorded account keep their pinned identity. Both credentials
                // were independently verified against STS before this version-checked replacement.
                if (row.getVerifiedAccountId() != null || !historical(row)) row.setVerifiedAccountId(account);
                row.setAccessKeyCiphertext(candidate.getAccessKeyCiphertext());
                row.setSecretKeyCiphertext(candidate.getSecretKeyCiphertext());
                row.setLastTestTime(Instant.now());
                row.setLastTestResult("CAPABILITY_VERIFIED");
            }
            row.setUpdatedBy(actor());
            if ((recoverCleanup ? configs.updateAfterCleanupProof(row) : configs.update(row)) != 1) throw StorageFailure.conflict();
            if (recoverCleanup && row.isCleanupReferenced()) {
                configs.captureCleanupRoute(id);
                var generation=configs.capturedGeneration(id);
                if (generation==null) throw StorageFailure.conflict();
                var directories=scope.stream().filter(AwsStorageConfigMapper.ProbePrefix::exactDirectory).toList();
                if (!directories.isEmpty()) {
                    configs.recordCleanupVerification(id,generation,actor(),CleanupProbeScope.serialize(scope));
                    configs.grantCleanupReplacement(id,generation,CleanupProbeScope.serialize(directories),LoginUser.required().userId());
                }
            }
            return StorageConfigResponse.from(visible(id,true));
        });
        List<String> changes = new java.util.ArrayList<>();
        if (rotate) changes.add("credentials");
        if (!Objects.equals(snapshot.getName(),candidate.getName())) changes.add("name");
        if (snapshot.getStatus() != candidate.getStatus()) changes.add("status");
        if (!Objects.equals(snapshot.getRegion(), candidate.getRegion())) changes.add("region");
        if (!Objects.equals(snapshot.getBucket(), candidate.getBucket())) changes.add("bucket");
        if (!Objects.equals(snapshot.getEndpoint(), candidate.getEndpoint())) changes.add("endpoint");
        if (!Objects.equals(snapshot.getKmsKeyId(), candidate.getKmsKeyId())) changes.add("kmsKeyId");
        if (!Objects.equals(snapshot.getPathStyleAccess(), candidate.getPathStyleAccess())) changes.add("pathStyleAccess");
        audit.info("requestId={} storageConfig={} version={} actor={} action={} result=OK changed={}",org.slf4j.MDC.get("requestId"),id,snapshot.getConfigVersion()+1,
                actor(),rotate ? "ROTATE" : "EDIT",String.join(",",changes));
        return result;
    }

    private static void checkEdit(AwsStorageConfig row, StorageConfigRequest request) {
        if (pending(row) || row.isMigrating()
                || (request.status == EnabledStatus.DISABLED && row.isBound())
                || ((historical(row) || request.accessKey != null) && StorageConfigValues.destinationChanged(row,request)))
            throw StorageFailure.conflict();
    }

    @Transactional(readOnly = true)
    public StorageConfigDataPurge.Impact deletionImpact(long id) {
        if (visible(id,true).isMigrating()) throw StorageFailure.deletionBusy();
        return purge.impact(id);
    }

    public void delete(long id) {
        try {
            Long version = tx.execute(status -> {
                var row = locked(id,null);
                if (row.isMigrating()) throw StorageFailure.deletionBusy();
                purge.delete(id,LoginUser.required().userId());
                return row.getConfigVersion();
            });
            log(id,version,"DELETE_DATABASE_ONLY","OK");
        } catch (org.springframework.dao.DataIntegrityViolationException conflict) {
            throw StorageFailure.deletionSharedHistory();
        } catch (org.springframework.dao.PessimisticLockingFailureException busy) {
            throw StorageFailure.deletionBusy();
        }
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public StorageConnectionResult testConnection(long id) {
        var report=runConnectionTest(id,true);
        return new StorageConnectionResult(report.success(),report.testedAt(),report.message());
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public StorageDiagnosticsResult diagnoseConnection(long id) {return runConnectionTest(id,false);}

    private StorageDiagnosticsResult runConnectionTest(long id,boolean legacyErrors) {
        var deadline = new StorageProbeVerifier.Deadline();
        var snapshot = visible(id,true);
        Instant started = Instant.now();
        var outcome = checks.test(snapshot, deadline);
        if (pending(snapshot)) {
            // Keep the cleanup status visible. A read-only check must never claim or delete a pending probe.
            log(id,snapshot.getConfigVersion(),"TEST",outcome.message());
            if(legacyErrors)StorageDependencyErrors.throwIfUnavailable(outcome.message());
            return new StorageDiagnosticsResult(outcome.success(),started,outcome.message(),outcome.steps(),true,true);
        }
        Long version = tx.execute(status -> {
            var row = locked(id,snapshot.getConfigVersion());
            if (row.getLastTestTime() != null && row.getLastTestTime().isAfter(started)) throw StorageFailure.conflict();
            row.setLastTestTime(started);
            row.setLastTestResult(outcome.message());
            row.setUpdatedBy(actor());
            // Test metadata does not change the routing fingerprint or invalidate a migration pin.
            if (outcome.success() && row.getProbeProgress() == null && row.getVerifiedAccountId() == null && !historical(row) && !row.isMigrating()) {
                row.setVerifiedAccountId(outcome.accountId());
                if (configs.update(row) != 1) throw StorageFailure.conflict();
                return row.getConfigVersion() + 1;
            }
            if (configs.recordTest(row) != 1) throw StorageFailure.conflict();
            return row.getConfigVersion();
        });
        log(id,version,"TEST",outcome.message());
        if(legacyErrors)StorageDependencyErrors.throwIfUnavailable(outcome.message());
        return new StorageDiagnosticsResult(outcome.success(),started,outcome.message(),outcome.steps(),false,true);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public StorageConnectionResult cleanupProbe(long id) {
        var snapshot = visible(id,true);
        if (!pending(snapshot)) throw StorageFailure.conflict();
        var recovery = checks.recover(snapshot,null,null,new StorageProbeVerifier.Deadline());
        log(id,snapshot.getConfigVersion(),"CLEANUP",recovery.message());
        StorageDependencyErrors.throwIfUnavailable(recovery.message());
        if (recovery.message().equals("CLEANUP_TOMBSTONE") || recovery.message().equals("CLEANUP_PENDING"))
            throw StorageFailure.continuation();
        return new StorageConnectionResult(recovery.success(),Instant.now(),recovery.message());
    }

    /** Authorize the project/merchant and derive its root first. Call before the binding transaction,
     * then lock the configuration, recheck scope/status and compare the returned version before binding. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public long verifyForBinding(long id, String proposedRoot) {
        var deadline = new StorageProbeVerifier.Deadline();
        var initial = visible(id,true);
        if (initial.getStatus() != EnabledStatus.ENABLED || initial.isMigrating() || proposedRoot == null || proposedRoot.isBlank())
            throw StorageFailure.conflict();
        String proof = verificationProof(initial,"BIND",proposedRoot);
        if (pending(initial)) continueRecovery(initial,null,proof,deadline);
        var row = sameDestination(initial);
        var outcome = checks.verify(row,row,proof,"BIND",proposedRoot,deadline);
        requireVerified(id,row.getConfigVersion(),"VERIFY_BINDING",outcome);
        long version = tx.execute(status -> {
            var current = locked(id,row.getConfigVersion());
            if (pending(current) || current.isMigrating() || current.getStatus() != EnabledStatus.ENABLED) throw StorageFailure.conflict();
            checks.consume(current,proof);
            if (current.getVerifiedAccountId() == null && !historical(current)) {
                current.setVerifiedAccountId(outcome.accountId());
                current.setUpdatedBy(actor());
                if (configs.update(current) != 1) throw StorageFailure.conflict();
                return current.getConfigVersion() + 1;
            }
            return current.getConfigVersion();
        });
        log(id,version,"VERIFY_BINDING",outcome.message());
        return version;
    }

    private AwsStorageConfig sameDestination(AwsStorageConfig snapshot) {
        var current = visible(snapshot.getId(),true);
        if (!Objects.equals(snapshot.getConfigVersion(),current.getConfigVersion())
                || !Objects.equals(snapshot.getDestinationFingerprint(),current.getDestinationFingerprint()))
            throw StorageFailure.conflict();
        return current;
    }

    private void continueRecovery(AwsStorageConfig snapshot,AwsStorageConfig candidate,String proof,StorageProbeVerifier.Deadline deadline) {
        var recovered = checks.recover(snapshot,candidate,proof,deadline);
        StorageDependencyErrors.throwIfUnavailable(recovered.message());
        if (!recovered.success()) {
            if ("CLEANUP_TOMBSTONE".equals(recovered.message())) throw StorageFailure.continuation();
            if ("CLEANUP_PENDING".equals(recovered.message())) throw StorageFailure.continuation();
            throw StorageFailure.verification(recovered);
        }
        if (!checks.ready(visible(snapshot.getId(),true),proof)) throw StorageFailure.continuation();
    }

    private static void requireVerified(long id,long version,String operation,StorageConnectionCheck.Outcome outcome) {
        if (!outcome.success()) {
            log(id,version,operation,outcome.message());
            StorageDependencyErrors.throwIfUnavailable(outcome.message());
            throw StorageFailure.verification(outcome);
        }
    }

    private String verificationProof(AwsStorageConfig row,String operation,String root,String... credentials) {
        var inputs = new java.util.ArrayList<>(List.of(operation,actor(),row.getId().toString(),
                row.getConfigVersion().toString(),row.getDestinationFingerprint(),root));
        inputs.addAll(List.of(credentials));
        return cipher.verificationProof(inputs.toArray(String[]::new));
    }

    private static boolean pending(AwsStorageConfig row) {
        return row.getProbeCleanup() != null || "CLEANUP_PENDING".equals(row.getLastTestResult()) || "CLEANUP_TOMBSTONE".equals(row.getLastTestResult());
    }

    private AwsStorageConfig locked(long id, Long expected) {
        if (configs.selectByIdForUpdate(id) == null) throw StorageFailure.missing();
        var row = visible(id,true);
        if (expected != null && !Objects.equals(row.getConfigVersion(),expected)) throw StorageFailure.conflict();
        return row;
    }

    private AwsStorageConfig visible(long id, boolean write) {
        if (id < 1) throw StorageFailure.invalid();
        var row = configs.selectVisible(id,LoginUser.required().userId(),write);
        if (row == null) throw StorageFailure.missing();
        return row;
    }

    private void encryptPair(AwsStorageConfig row, StorageConfigRequest r) {
        row.setAccessKeyCiphertext(cipher.encrypt(r.accessKey));
        row.setSecretKeyCiphertext(cipher.encrypt(r.secretKey));
    }

    private static boolean historical(AwsStorageConfig row) {
        return row.isBound() || row.isFileReferenced() || row.isCleanupReferenced() || row.getFirstBoundAt() != null;
    }

    private static String actor() { return "user:" + LoginUser.required().userId(); }

    private static void log(long id, Long version, String action, String result) {
        audit.info("requestId={} storageConfig={} version={} actor={} action={} result={}",
                org.slf4j.MDC.get("requestId"),id,version,actor(),action,result);
    }
}
