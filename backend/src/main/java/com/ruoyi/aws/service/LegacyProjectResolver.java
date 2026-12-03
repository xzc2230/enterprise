package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.domain.AwsValues.FolderStatus;
import com.ruoyi.aws.domain.StorageProject;
import com.ruoyi.aws.mapper.FileFolderMapper;
import com.ruoyi.aws.mapper.ProjectManagementMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Resolves legacy context only from the authenticated subject's current project grants. */
@Service
public class LegacyProjectResolver {
    private final ProjectManagementMapper projects;
    private final FileFolderMapper folders;
    private final AwsProjectAccessService access;
    public LegacyProjectResolver(ProjectManagementMapper projects,FileFolderMapper folders,AwsProjectAccessService access) {
        this.projects=projects;this.folders=folders;this.access=access;
    }

    @Transactional
    public long project(Long id,String merchantNo,boolean writable) {
        if (merchantNo!=null && (merchantNo.isBlank() || !merchantNo.equals(merchantNo.strip()))) throw StorageFailure.invalidProject();
        var user=LoginUser.required();
        if(id==null) {
            Long chosen=null;
            for(long offset=0;;offset+=200) {
                var page=projects.page(merchantNo,user.userId(),offset,200);
                for(var candidate:page) {
                    if(writable && (candidate.status()!=EnabledStatus.ENABLED || projects.frozen(candidate.id()))) continue;
                    if(chosen!=null) throw StorageFailure.invalidUpload("LEGACY_PROJECT_AMBIGUOUS","Multiple authorized projects are eligible; provide projectId");
                    chosen=candidate.id();
                }
                if(page.size()<200)break;
            }
            if(chosen==null)throw StorageFailure.invalidUpload("LEGACY_PROJECT_REQUIRED","No eligible authorized project; provide projectId or configure a project");
            id=chosen;
        }
        StorageProject row=writable?access.requireWritable(id,user):access.requireReadable(id,user);
        if(merchantNo!=null && !merchantNo.equals(row.getMerchantNo()))throw StorageFailure.missingProject();
        return row.getId();
    }

    @Transactional(readOnly=true)
    public long folder(long projectId,Long folderId) {
        access.requireReadable(projectId,LoginUser.required());
        if(folderId==null) {
            var roots=folders.selectList(projectId,null).stream().filter(f->f.getStatus()==FolderStatus.ACTIVE).toList();
            if(roots.size()!=1)throw StorageFailure.invalidUpload("LEGACY_FOLDER_REQUIRED","Provide an active folderId in this project");
            folderId=roots.getFirst().getId();
        }
        if(folderId<1)throw StorageFailure.invalidMetadata();
        var folder=folders.selectById(folderId);
        // A caller may not discover a different project's folder by supplying its ID.
        if(folder==null || folder.getProjectId()!=projectId)throw StorageFailure.metadataMissing();
        if(folder.getStatus()!=FolderStatus.ACTIVE)throw StorageFailure.metadataConflict();
        return folderId;
    }
}
