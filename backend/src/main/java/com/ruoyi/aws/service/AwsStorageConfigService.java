package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.dto.*;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.storage.AwsCredentialCipher;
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
    private final TransactionTemplate tx;

    public AwsStorageConfigService(AwsStorageConfigMapper configs, AwsCredentialCipher cipher,
                                   StorageConnectionCheck checks, TransactionTemplate tx) {
        this.configs = configs;
        this.cipher = cipher;
        this.checks = checks;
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
        row.setCreatedBy(actor());
        encryptPair(row, request);
        var result = tx.execute(status -> {
            configs.insert(row);
            return StorageConfigResponse.from(visible(row.getId(),true));
        });
        log(row.getId(),0L,"CREATE","OK");
        return result;
    }

    public StorageConfigResponse update(long id, StorageConfigRequest request) {
        StorageConfigValues.validate(request,false);
        var snapshot = visible(id,true);
        checkEdit(snapshot, request);
        boolean rotate = request.accessKey != null;
        var candidate = new AwsStorageConfig();
        BeanUtils.copyProperties(snapshot, candidate);
        StorageConfigValues.apply(candidate,request);
        String verifiedAccount = null;
        if (rotate) {
            encryptPair(candidate,request);
            var outcome = checks.rotate(snapshot,candidate);
            if (!outcome.success()) {
                log(id,snapshot.getConfigVersion(),"ROTATE",outcome.message());
                if (List.of("NETWORK_ERROR","DNS_ERROR","TIMEOUT").contains(outcome.message())) throw StorageFailure.unavailable();
                throw StorageFailure.conflict();
            }
            verifiedAccount = outcome.accountId();
        }
        String account = verifiedAccount;
        var result = tx.execute(status -> {
            var row = locked(id, snapshot.getConfigVersion());
            checkEdit(row,request);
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
                row.setLastTestResult("OK");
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
        audit.info("storageConfig={} version={} actor={} action={} result=OK changed={}",id,snapshot.getConfigVersion()+1,
                actor(),rotate ? "ROTATE" : "EDIT",String.join(",",changes));
        return result;
    }

    private static void checkEdit(AwsStorageConfig row, StorageConfigRequest request) {
        if (row.isMigrating() || (request.status == EnabledStatus.DISABLED && row.isBound())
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

    public StorageConnectionResult testConnection(long id) {
        var snapshot = visible(id,true);
        Instant started = Instant.now();
        var outcome = checks.test(snapshot);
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
        audit.info("storageConfig={} version={} actor={} action={} result={}",id,version,actor(),action,result);
    }
}
