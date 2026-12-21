package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.domain.AwsValues.FolderStatus;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.domain.FileFolder;
import com.ruoyi.aws.domain.StorageProject;
import com.ruoyi.aws.dto.ProjectRequest;
import com.ruoyi.aws.dto.ProjectResponse;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.mapper.FileFolderMapper;
import com.ruoyi.aws.mapper.ProjectManagementMapper;
import com.ruoyi.aws.mapper.StorageProjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

@Service
public class AwsProjectService {
    private static final Logger audit = LoggerFactory.getLogger(AwsProjectService.class);
    private final AwsProjectAccessService access;
    private final ProjectManagementMapper management;
    private final StorageProjectMapper projects;
    private final FileFolderMapper folders;
    private final AwsStorageConfigMapper configs;
    private final AwsStorageConfigService storage;
    private final TransactionTemplate tx;

    public AwsProjectService(AwsProjectAccessService access, ProjectManagementMapper management,
                             StorageProjectMapper projects, FileFolderMapper folders, AwsStorageConfigMapper configs,
                             AwsStorageConfigService storage, TransactionTemplate tx) {
        this.access = access;
        this.management = management;
        this.projects = projects;
        this.folders = folders;
        this.configs = configs;
        this.storage = storage;
        // Read authorization again after potentially waiting for configuration locks during admission.
        this.tx = new TransactionTemplate(tx.getTransactionManager(),tx);
        this.tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public record Page(List<ProjectResponse> items, long total) {}

    @Transactional(readOnly = true)
    public Page list(String merchantNo, int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 200) throw StorageFailure.invalidProject();
        long user = LoginUser.required().userId();
        String merchant = merchantNo == null || merchantNo.isBlank() ? null : merchantNo.trim();
        return new Page(management.page(merchant,user,(long)(page - 1) * pageSize,pageSize),
                management.count(merchant,user));
    }

    @Transactional(readOnly = true)
    public ProjectResponse get(long id) {
        access.requireReadable(id, LoginUser.required());
        return detail(id);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    // Audit identity always comes from the authenticated subject, including for internal callers.
    public long create(ProjectRequest request, String operator) {
        return createProject(request).id();
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ProjectResponse createProject(ProjectRequest r) {
        validate(r,true);
        LoginUser user = LoginUser.required();
        String merchant = merchant(r.merchantNo(),user,false);
        if (!segment(merchant,32)) throw StorageFailure.invalidProject();
        if (management.hasProject(merchant)) throw StorageFailure.projectMerchantExists();
        String root = "merchant/" + merchant + "/project/" + r.projectCode();
        long verified = storage.verifyForBinding(r.storageConfigId(),root);
        String actor = actor(user);
        var project = new StorageProject();
        project.setMerchantNo(merchant);
        project.setProjectCode(r.projectCode());
        project.setProjectName(r.projectName());
        project.setRootPrefix(root);
        project.setStorageConfigId(r.storageConfigId());
        project.setCurrency(r.currency());
        project.setStatus(r.status() == null ? EnabledStatus.ENABLED : r.status());
        project.setCreatedBy(actor);
        try {
            var response = tx.execute(status -> {
                if (!merchant.equals(merchant(merchant,user,true))) throw StorageFailure.projectConflict();
                // The merchant row lock serializes new projects even when they use different storage configurations.
                if (management.hasProject(merchant)) throw StorageFailure.projectMerchantExists();
                project.setLegacyDefault(true);
                lockConfig(r.storageConfigId());
                requireConfig(r.storageConfigId(),user);
                if (projects.insertVerified(project,verified) != 1) throw StorageFailure.projectConflict();
                var folder = new FileFolder();
                folder.setProjectId(project.getId());
                folder.setFolderName("/");
                folder.setPathCache("/");
                folder.setDepth(0);
                folder.setStatus(FolderStatus.ACTIVE);
                folder.setCreatedBy(actor);
                if (folders.insert(folder) != 1) throw StorageFailure.projectConflict();
                management.saveCurrency(project,thisMonth(),r.currency(),actor);
                return detail(project.getId());
            });
            log(project.getId(),user,"CREATE");
            return response;
        } catch (DuplicateKeyException duplicate) {
            throw StorageFailure.projectConflict();
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ProjectResponse update(long id, ProjectRequest r) {
        validate(r,false);
        var user = LoginUser.required();
        var snapshot = access.requireReadable(id,user);
        boolean rebind = r.storageConfigId() != null && !r.storageConfigId().equals(snapshot.getStorageConfigId());
        Long verified = null;
        if (rebind) {
            if (management.bindingLocked(id)) throw StorageFailure.projectConflict();
            verified = storage.verifyForBinding(r.storageConfigId(),snapshot.getRootPrefix());
        }
        final Long proof = verified;
        String actor = actor(user);
        var result = tx.execute(status -> {
            var current = access.requireScoped(id,user,true);
            if (!Objects.equals(current.getBindingVersion(),snapshot.getBindingVersion())) throw StorageFailure.projectConflict();
            long source = current.getStorageConfigId();
            if (proof != null) {
                long target = r.storageConfigId();
                lockConfig(Math.min(source,target));
                lockConfig(Math.max(source,target));
                requireConfig(target,user);
                if (projects.rebindEmpty(id,source,target,current.getBindingVersion(),proof,actor) != 1)
                    throw StorageFailure.projectConflict();
            } else if (r.status() == EnabledStatus.ENABLED && current.getStatus() == EnabledStatus.DISABLED) {
                if (lockConfig(source).getStatus() != EnabledStatus.ENABLED) throw StorageFailure.projectConflict();
            }
            if (r.currency() != null) {
                LocalDate month = r.currencyEffectiveFrom();
                if (!thisMonth().plusMonths(1).equals(month)) throw StorageFailure.invalidProject();
                if (management.overlapsBill(id,month,month.plusMonths(1))) throw StorageFailure.projectConflict();
                management.saveCurrency(current,month,r.currency(),actor);
            }
            current.setProjectName(r.projectName());
            current.setStatus(r.status());
            current.setUpdatedBy(actor);
            if (projects.update(current) != 1) throw StorageFailure.projectConflict();
            return detail(id);
        });
        log(id,user,"UPDATE");
        return result;
    }

    public void delete(long id) {
        var user = LoginUser.required();
        try {
            tx.executeWithoutResult(status -> {
                var current = access.requireScoped(id,user,true);
                lockConfig(current.getStorageConfigId());
                if (management.retireMembership(current.getStorageConfigId()) != 1) throw StorageFailure.projectConflict();
                management.deleteCurrencyHistory(id);
                // Follow actual parent links even when an older folder's cached depth is stale.
                while (management.deleteLeafFolders(id) > 0) {
                    // Each successful pass removes at least one row from the locked project.
                }
                management.deleteScopes(id);
                if (management.deleteProject(id) != 1) throw StorageFailure.projectConflict();
            });
        } catch (DataIntegrityViolationException retainedHistory) {
            throw StorageFailure.projectConflict();
        }
        log(id,user,"DELETE");
    }

    private String merchant(String requested, LoginUser user, boolean lock) {
        String merchant = management.scopedMerchant(requested,user.userId(),lock);
        if (merchant == null) throw StorageFailure.missingProject();
        return merchant;
    }

    private AwsStorageConfig lockConfig(long id) {
        var config = configs.selectByIdForUpdate(id);
        if (config == null) throw StorageFailure.missing();
        return config;
    }

    private void requireConfig(long id, LoginUser user) {
        var status = management.lockBindingGrants(id,user.userId());
        if (status == null) throw StorageFailure.missing();
        if (status != EnabledStatus.ENABLED) throw StorageFailure.projectConflict();
    }

    private ProjectResponse detail(long id) {
        var response = management.detail(id);
        if (response == null) throw StorageFailure.missingProject();
        return response;
    }

    private static void validate(ProjectRequest r, boolean create) {
        if (r == null || r.projectName() == null || r.projectName().isBlank() || r.projectName().length() > 128
                || r.projectName().chars().anyMatch(Character::isISOControl)
                || (r.storageConfigId() != null && r.storageConfigId() < 1)
                || (r.currency() != null && !r.currency().matches("[A-Z]{3}"))) throw StorageFailure.invalidProject();
        if (create) {
            if (!segment(r.merchantNo(),32) || !segment(r.projectCode(),64) || r.storageConfigId() == null
                    || r.currency() == null || r.currencyEffectiveFrom() != null) throw StorageFailure.invalidProject();
        } else if (r.merchantNo() != null || r.projectCode() != null || r.status() == null
                || (r.currency() == null) != (r.currencyEffectiveFrom() == null)) throw StorageFailure.invalidProject();
    }

    private static boolean segment(String value, int max) {
        return value != null && !value.isBlank() && value.length() <= max && value.equals(value.strip())
                && !value.equals(".") && !value.equals("..") && !value.contains("/") && !value.contains("\\")
                && value.chars().noneMatch(Character::isISOControl);
    }

    private static LocalDate thisMonth() { return LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1); }
    private static String actor(LoginUser user) { return "user:" + user.userId(); }
    private static void log(long id, LoginUser user, String action) {
        audit.info("requestId={} project={} actor={} action={} result=OK", MDC.get("requestId"),id,actor(user),action);
    }
}
