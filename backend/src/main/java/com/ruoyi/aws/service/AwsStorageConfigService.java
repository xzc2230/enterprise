package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.dto.*;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.mapper.StorageProbeMapper.Root;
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

    public AwsStorageConfigService(AwsStorageConfigMapper configs, AwsCredentialCipher cipher,
                                   StorageConnectionCheck checks, TransactionTemplate tx, EndpointPolicy endpoints) {
        this.configs = configs;
        this.cipher = cipher;
        this.checks = checks;
        this.endpoints = endpoints;
        this.tx = tx;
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
        if (rotate && pending(snapshot)) {
            if (StorageConfigValues.destinationChanged(snapshot,request)) throw StorageFailure.conflict();
            // Old credentials may have been revoked. Use only the submitted pair on the persisted route
            // and verify its STS account against the durable receipt before deleting any object version.
            var cleanup = new AwsStorageConfig();
            BeanUtils.copyProperties(snapshot, cleanup);
            encryptPair(cleanup, request);
            var recovered = checks.recover(cleanup, true, deadline);
            if (!recovered.success()) throw StorageFailure.conflict();
            snapshot = visible(id, true);
            if (snapshot.getVerifiedAccountId() == null) snapshot.setVerifiedAccountId(recovered.accountId());
        }
        checkEdit(snapshot, request);
        var bindings = rotate ? checks.roots(id) : List.<Root>of();
        var candidate = new AwsStorageConfig();
        BeanUtils.copyProperties(snapshot, candidate);
        StorageConfigValues.apply(candidate,request);
        endpoints.endpoint(candidate.getEndpoint());
        String verifiedAccount = null;
        if (rotate) {
            encryptPair(candidate,request);
            var outcome = checks.verify(snapshot,candidate,bindings,bindings,deadline);
            if (!outcome.success()) {
                log(id,snapshot.getConfigVersion(),"ROTATE",outcome.message());
                if (List.of("NETWORK_ERROR","DNS_ERROR","TIMEOUT").contains(outcome.message())) throw StorageFailure.unavailable();
                throw StorageFailure.conflict();
            }
            verifiedAccount = outcome.accountId();
        }
        String account = verifiedAccount;
        long version = snapshot.getConfigVersion();
        var result = tx.execute(status -> {
            var row = locked(id, version);
            checkEdit(row,request);
            if (rotate && !bindings.equals(checks.roots(id))) throw StorageFailure.conflict();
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
            if (configs.update(row) != 1) throw StorageFailure.conflict();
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
        if (pending(row) || row.isMigrating() || (request.status == EnabledStatus.DISABLED && row.isBound())
                || ((historical(row) || request.accessKey != null) && StorageConfigValues.destinationChanged(row,request)))
            throw StorageFailure.conflict();
    }

    public void delete(long id) {
        Long version = tx.execute(status -> {
            var row = locked(id,null);
            if (historical(row) || row.isMigrating() || configs.deleteUnused(id) != 1) throw StorageFailure.conflict();
            return row.getConfigVersion();
        });
        log(id,version,"DELETE","OK");
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public StorageConnectionResult testConnection(long id) {
        var deadline = new StorageProbeVerifier.Deadline();
        var initial = visible(id,true);
        if (pending(initial)) {
            var recovery = checks.recover(initial, false, deadline);
            if (!recovery.success()) {
                log(id, initial.getConfigVersion(), "CLEANUP", recovery.message());
                return new StorageConnectionResult(false,Instant.now(),recovery.message());
            }
        }
        var snapshot = visible(id,true);
        Instant started = Instant.now();
        var outcome = checks.test(snapshot, deadline);
        Long version = tx.execute(status -> {
            var row = locked(id,snapshot.getConfigVersion());
            if (row.getLastTestTime() != null && row.getLastTestTime().isAfter(started)) throw StorageFailure.conflict();
            row.setLastTestTime(started);
            row.setLastTestResult(outcome.message());
            row.setUpdatedBy(actor());
            // Test metadata does not change the routing fingerprint or invalidate a migration pin.
            if (outcome.success() && row.getVerifiedAccountId() == null && !historical(row) && !row.isMigrating()) {
                row.setVerifiedAccountId(outcome.accountId());
                if (configs.update(row) != 1) throw StorageFailure.conflict();
                return row.getConfigVersion() + 1;
            }
            if (configs.recordTest(row) != 1) throw StorageFailure.conflict();
            return row.getConfigVersion();
        });
        log(id,version,"TEST",outcome.message());
        return new StorageConnectionResult(outcome.success(),started,outcome.message());
    }

    /** Authorize the project/merchant and derive its root first. Call before the binding transaction,
     * then lock the configuration, recheck scope/status and compare the returned version before binding. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public long verifyForBinding(long id, String proposedRoot) {
        var deadline = new StorageProbeVerifier.Deadline();
        var initial = visible(id, true);
        if (pending(initial) && !checks.recover(initial, false, deadline).success()) throw StorageFailure.conflict();
        var row = visible(id,true);
        if (row.getStatus() != EnabledStatus.ENABLED || row.isMigrating() || proposedRoot == null || proposedRoot.isBlank())
            throw StorageFailure.conflict();
        var bindings = checks.roots(id);
        var outcome = checks.verify(row, row, bindings, List.of(new Root(null, proposedRoot, 0)), deadline);
        if (!outcome.success()) {
            log(id, row.getConfigVersion(), "VERIFY_BINDING", outcome.message());
            throw StorageFailure.conflict();
        }
        long version = tx.execute(status -> {
            var current = locked(id, row.getConfigVersion());
            if (pending(current) || current.isMigrating() || current.getStatus() != EnabledStatus.ENABLED
                    || !bindings.equals(checks.roots(id))) throw StorageFailure.conflict();
            if (current.getVerifiedAccountId() == null && !historical(current)) {
                current.setVerifiedAccountId(outcome.accountId());
                current.setUpdatedBy(actor());
                if (configs.update(current) != 1) throw StorageFailure.conflict();
                return current.getConfigVersion() + 1;
            }
            return current.getConfigVersion();
        });
        log(id, version, "VERIFY_BINDING", outcome.message());
        return version;
    }

    private static boolean pending(AwsStorageConfig row) { return "CLEANUP_PENDING".equals(row.getLastTestResult()); }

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
        return row.isBound() || row.isFileReferenced() || row.getFirstBoundAt() != null;
    }

    private static String actor() { return "user:" + LoginUser.required().userId(); }

    private static void log(long id, Long version, String action, String result) {
        audit.info("requestId={} storageConfig={} version={} actor={} action={} result={}",
                org.slf4j.MDC.get("requestId"),id,version,actor(),action,result);
    }
}
