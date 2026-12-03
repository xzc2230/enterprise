package com.ruoyi.aws.service;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.ruoyi.aws.domain.AwsValues.*;
import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.dto.LegacyVersionConfigRequest;
import com.ruoyi.aws.dto.ReleaseRequest;
import com.ruoyi.aws.mapper.LegacyReleaseIdMapper;
import com.ruoyi.aws.mapper.StorageProjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/** Translates the original API to current releases; the ID mapping is never inferred. */
@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class LegacyVersionConfigService {
    private final AwsReleaseService releases;
    private final LegacyProjectResolver projects;
    private final LegacyReleaseIdMapper ids;
    private final StorageProjectMapper projectRows;
    private final MetadataAccess db;
    private final AwsDownloadTokenService tokens;
    private static final Pattern LINK=Pattern.compile("^/api/aws/files/([1-9][0-9]*)/download\\?token=([A-Za-z0-9_-]+)$");

    public LegacyVersionConfigService(AwsReleaseService releases,LegacyProjectResolver projects,LegacyReleaseIdMapper ids,
            StorageProjectMapper projectRows,MetadataAccess db,AwsDownloadTokenService tokens) {
        this.releases=releases;this.projects=projects;this.ids=ids;this.projectRows=projectRows;this.db=db;this.tokens=tokens;
    }
    public record View(long id,long releaseId,String releaseNo,@JsonUnwrapped ReleaseRequest fields,String status,
            Instant publishTime,String merchantNo,String configType,String downloadUrl,String manifestUrl,String fileMd5,Long fileSize) {}
    public record Page(List<View> items,long total) {}

    public Page list(Long projectId,String merchantNo,String platform,String channel,String type,String status,int page,int size) {
        long project=projects.project(projectId,merchantNo,false);
        String releaseType=type==null || type.isBlank()?null:type;
        if (releaseType!=null && !Set.of("package","hot").contains(releaseType)) throw StorageFailure.invalidRelease();
        String state=state(status);
        var found=releases.list(project,blank(platform),blank(channel),page,size,releaseType,state);
        return new Page(found.items().stream().map(this::view).toList(),found.total());
    }
    public View get(long id) { return view(releases.get(resolve(id))); }
    public View create(LegacyVersionConfigRequest input) {
        if (input.getId()!=null || (state(input.getStatus())!=null && !"DRAFT".equals(state(input.getStatus()))))
            throw StorageFailure.invalidRelease();
        return view(releases.create(request(input,null)));
    }
    public View edit(LegacyVersionConfigRequest input) {
        if (input.getId()==null) throw StorageFailure.invalidRelease();
        long release=resolve(input.getId());
        var existing=releases.get(release);
        if (state(input.getStatus())!=null && !existing.status().name().equals(state(input.getStatus())))
            throw StorageFailure.invalidRelease();
        return view(releases.edit(release,request(input,existing)));
    }
    public View publish(long id) { return view(releases.publish(resolve(id))); }
    public View offline(long id) { return view(releases.offline(resolve(id))); }
    public long copy(long id) { return view(releases.copy(resolve(id))).id(); }
    public void delete(Long[] values) {
        if (values==null || values.length==0 || values.length>200) throw StorageFailure.invalidRelease();
        var mapped=new ArrayList<Long>();
        for (var id:values) {
            if (id==null) throw StorageFailure.invalidRelease();
            mapped.add(resolve(id));
        }
        releases.deleteDrafts(mapped);
    }
    private long resolve(long id) {
        if(id<1) throw StorageFailure.invalidRelease();
        var mapping=ids.find(id);
        if(mapping==null)throw StorageFailure.missingRelease();
        if(mapping.releaseId()==null && !ids.unimportedAccessible(id,com.ruoyi.auth.security.LoginUser.required().userId()))
            throw StorageFailure.missingRelease();
        if(mapping.releaseId()==null)throw StorageFailure.invalidUpload("LEGACY_CONFIG_NOT_IMPORTED",
                "Historical configuration has no sealed release import; select a current release or complete the legacy import");
        // Authorization happens in the current-release service before returning or modifying data.
        return mapping.releaseId();
    }
    private ReleaseRequest request(LegacyVersionConfigRequest input,AwsReleaseService.View existing) {
        Long requestedProject=input.getProjectId();
        if (requestedProject==null && existing!=null) requestedProject=existing.fields().projectId();
        long project=projects.project(requestedProject,input.getMerchantNo(),true);
        String type=input.getReleaseType()==null?input.getConfigType():input.getReleaseType();
        if(type==null || !Set.of("package","hot").contains(type)
                || (input.getConfigType()!=null && !input.getConfigType().equals(type)))throw StorageFailure.invalidRelease();
        var primary="package".equals(type)?FileRole.PACKAGE:FileRole.MANIFEST;
        List<ReleaseRequest.File> files=input.getFiles();
        Long selected=input.getFileId();
        var urls=new ArrayList<String>();
        if (input.getDownloadUrl()!=null && !input.getDownloadUrl().isBlank()) urls.add(input.getDownloadUrl());
        if (input.getManifestUrl()!=null && !input.getManifestUrl().isBlank()) urls.add(input.getManifestUrl());
        for (var url:urls) {
            var match=LINK.matcher(url);
            if (!match.matches())throw StorageFailure.invalidUpload("LEGACY_FILE_URL_REQUIRED",
                    "Use an uploaded fileId or a scoped file-center download URL");
            long fromUrl;
            try { fromUrl=Long.parseLong(match.group(1)); }
            catch(NumberFormatException e){throw StorageFailure.invalidRelease();}
            if (files==null && selected==null) {
                var grant=tokens.verify(match.group(2),fromUrl);
                if(grant.projectId()!=project)throw StorageFailure.releaseConflict();
            }
            if(selected!=null && selected!=fromUrl)throw StorageFailure.invalidRelease();
            selected=fromUrl;
        }
        if(files==null) {
            if(selected==null)throw StorageFailure.invalidRelease();
            files=List.of(new ReleaseRequest.File(selected,primary,0,true));
        } else if(selected!=null) {
            Long chosen=selected;
            if(files.stream().noneMatch(f->f!=null && chosen.equals(f.fileId()) && f.fileRole()==primary))
                throw StorageFailure.invalidRelease();
        }
        FileObject main=null;
        for (var binding:files) {
            if(binding==null || binding.fileId()==null || binding.fileId()<1)throw StorageFailure.invalidRelease();
            var file=db.files.selectById(binding.fileId());
            if(file==null || !Objects.equals(file.getProjectId(),project) || file.getStatus()!=FileStatus.AVAILABLE)
                throw StorageFailure.releaseConflict();
            if(binding.fileRole()==primary)main=file;
        }
        if(main!=null && ((input.getFileMd5()!=null && !Objects.equals(input.getFileMd5(),main.getMd5()))
                || (input.getFileSize()!=null && !Objects.equals(input.getFileSize(),main.getSizeBytes()))))
            throw StorageFailure.invalidRelease();
        return new ReleaseRequest(project,input.getPlatform(),input.getChannel(),type,input.getVersion(),input.getMinVersion(),
                input.getForceUpdate(),input.getRedirectToStore(),input.getTitle(),input.getContent(),files);
    }
    private View view(AwsReleaseService.View release) {
        // get/list/create already authorize the project; mapping contains IDs only, never copied business data.
        ids.ensure(release.id());
        long apiId=ids.apiId(release.id());
        var fields=release.fields();
        var primary="package".equals(fields.releaseType())?FileRole.PACKAGE:FileRole.MANIFEST;
        FileObject main=null;
        for(var file:fields.files()) if(file.fileRole()==primary) { main=db.files.selectById(file.fileId());break; }
        String url=main==null?null:tokens.link(fields.projectId(),main.getId(),null);
        return new View(apiId,release.id(),release.releaseNo(),fields,release.status().name().toLowerCase(Locale.ROOT),release.publishTime(),
                projectRows.selectById(fields.projectId()).getMerchantNo(),fields.releaseType(),
                primary==FileRole.PACKAGE?url:null,primary==FileRole.MANIFEST?url:null,
                main==null?null:main.getMd5(),main==null?null:main.getSizeBytes());
    }
    private static String blank(String text) { return text==null || text.isBlank()?null:text; }
    private static String state(String status) {
        if (blank(status)==null) return null;
        try { return ReleaseStatus.valueOf(status.toUpperCase(Locale.ROOT)).name(); }
        catch(IllegalArgumentException e){throw StorageFailure.invalidRelease();}
    }
}
