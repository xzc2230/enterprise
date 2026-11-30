package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.domain.StorageProject;
import com.ruoyi.aws.mapper.ProjectManagementMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AwsProjectAccessService {
    private final ProjectManagementMapper projects;

    public AwsProjectAccessService(ProjectManagementMapper projects) { this.projects = projects; }

    public StorageProject requireReadable(long projectId, LoginUser user) {
        return requireScoped(projectId,user,false);
    }

    /** Joins the caller's write transaction so disable, migration and deletion serialize with its writes. */
    @Transactional(propagation = Propagation.MANDATORY)
    public StorageProject requireWritable(long projectId, LoginUser user) {
        return writable(requireScoped(projectId,user,true));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    StorageProject requireWritable(long recoverySessionId) {
        var row=projects.uploadRecoveryProject(recoverySessionId);
        if (row==null) throw StorageFailure.metadataConflict();
        return writable(row);
    }

    /** The storage worker already locked this project and will validate its file/config binding before writing. */
    @Transactional(propagation = Propagation.MANDATORY)
    StorageProject requireWritable(StorageProject locked) {
        if (locked==null) throw StorageFailure.projectConflict();
        return writable(locked);
    }

    private StorageProject writable(StorageProject row) {
        if (row.getStatus() != EnabledStatus.ENABLED || projects.frozen(row.getId())) throw StorageFailure.projectConflict();
        return row;
    }

    StorageProject requireScoped(long projectId, LoginUser user, boolean lock) {
        if (projectId <= 0) throw StorageFailure.invalidProject();
        StorageProject row = projects.scopedProject(projectId,user.userId(),lock);
        if (row == null) throw StorageFailure.missingProject();
        return row;
    }
}
