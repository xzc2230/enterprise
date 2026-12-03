package com.ruoyi.aws.service;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.domain.AwsValues.*;
import com.ruoyi.aws.dto.ReleaseRequest;
import com.ruoyi.aws.dto.ReleaseRequest.File;
import com.ruoyi.aws.mapper.VersionReleaseFileMapper;
import com.ruoyi.aws.mapper.VersionReleaseMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class AwsReleaseService {
    private final MetadataAccess db;
    private final VersionReleaseMapper releases;
    private final VersionReleaseFileMapper links;
    private final ReleaseCacheEvictions evictions;

    AwsReleaseService(MetadataAccess db,VersionReleaseMapper releases,VersionReleaseFileMapper links,ReleaseCacheEvictions evictions) {
        this.db=db;
        this.releases=releases;
        this.links=links;
        this.evictions=evictions;
    }

    public record View(long id,String releaseNo,@JsonUnwrapped ReleaseRequest fields,ReleaseStatus status,Instant publishTime) {}
    public record Page(List<View> items,long total) {}
    private record Role(long fileId,FileRole role) {}

    @Transactional(readOnly=true)
    public Page list(long project,String platform,String channel,int page,int size) {
        return list(project,platform,channel,page,size,null,null);
    }

    public Page list(long project,String platform,String channel,int page,int size,String releaseType,String status) {
        if (page<1 || size<1 || size>200) throw StorageFailure.invalidRelease();
        db.readable(project);
        var filter=new VersionReleaseMapper.Filter(project,platform,channel,(long)(page-1)*size,size,releaseType,status);
        return new Page(releases.page(filter).stream().map(this::view).toList(),releases.count(filter));
    }

    @Transactional(readOnly=true)
    public View get(long id) {
        var r=find(id);
        db.readable(r.getProjectId());
        return view(r);
    }

    public View create(ReleaseRequest input) {
        var project=db.writable(MetadataAccess.id(input.projectId()));
        validate(input,true);
        var r=new VersionRelease();
        input.apply(r);
        r.setReleaseNo(UUID.randomUUID().toString());
        r.setProjectId(project.getId());
        r.setMerchantNo(project.getMerchantNo());
        r.setStatus(ReleaseStatus.DRAFT);
        r.setCreatedBy(MetadataAccess.actor());
        releases.insert(r);
        sync(r,input.files());
        return view(r);
    }

    public View edit(long id,ReleaseRequest input) {
        var r=locked(id);
        if (!r.getProjectId().equals(input.projectId()) || r.getStatus()==ReleaseStatus.PUBLISHED)
            throw StorageFailure.releaseConflict();
        if (r.getStatus()==ReleaseStatus.OFFLINE) {
            validate(input,false);
            var previous=files(id);
            var desired=new VersionRelease();
            input.apply(desired);
            desired.setProjectId(input.projectId());
            if (!ReleaseRequest.of(r,List.of()).equals(ReleaseRequest.of(desired,List.of())) ||
                    !new HashSet<>(previous).containsAll(input.files())) throw StorageFailure.releaseConflict();
        } else {
            validate(input,true);
            input.apply(r);
            r.setUpdatedBy(MetadataAccess.actor());
            checked(releases.update(r));
        }
        sync(r,input.files());
        return view(r);
    }

    public View copy(long id) {
        var r=locked(id);
        return create(ReleaseRequest.of(r,files(id)));
    }

    public void publish(long id,String operator) { publish(id); }
    public View publish(long id) {
        var r=locked(id);
        if (r.getStatus()!=ReleaseStatus.DRAFT) throw StorageFailure.releaseConflict();
        var files=files(id);
        validate(ReleaseRequest.of(r,files),true);
        if ("package".equals(r.getReleaseType()) && !text(r.getMinVersion(),32)) throw StorageFailure.invalidRelease();
        for (var f:files) available(r,f);
        r.setUpdatedBy(MetadataAccess.actor());
        int retiring=releases.auditRetirements(r);
        if (releases.offlineDimension(r)!=retiring) throw StorageFailure.releaseConflict();
        r.setPublishTime(Instant.now().truncatedTo(ChronoUnit.MICROS));
        return transition(r,ReleaseStatus.PUBLISHED);
    }

    public void offline(long id,String operator) { offline(id); }
    public View offline(long id) {
        var r=locked(id);
        if (r.getStatus()!=ReleaseStatus.PUBLISHED) throw StorageFailure.releaseConflict();
        return transition(r,ReleaseStatus.OFFLINE);
    }

    public void deleteDrafts(List<Long> ids) {
        if (ids==null || ids.isEmpty() || ids.size()>200) throw StorageFailure.invalidRelease();
        var ordered=ids.stream().distinct().map(this::find)
                .sorted(Comparator.comparing(VersionRelease::getProjectId).thenComparing(VersionRelease::getId)).toList();
        var locked=new ArrayList<VersionRelease>();
        for (var row:ordered) {
            var current=locked(row.getId());
            if (current.getStatus()!=ReleaseStatus.DRAFT) throw StorageFailure.releaseConflict();
            locked.add(current);
        }
        for (var row:locked) {
            sync(row,List.of());
            checked(releases.softDeleteDraft(row.getId(),MetadataAccess.actor()));
        }
    }

    private View transition(VersionRelease r,ReleaseStatus status) {
        r.setUpdatedBy(MetadataAccess.actor());
        String prior=r.getStatus().name();
        r.setStatus(status);
        checked(releases.update(r));
        checked(releases.auditTransition(r,prior,status==ReleaseStatus.PUBLISHED?"PUBLISH":"OFFLINE"));
        checked(releases.advanceGeneration(r.getProjectId()));
        evictions.enqueue(r);
        return view(r);
    }

    // Re-read after obtaining the same project lock used by file recycling and migration.
    private VersionRelease locked(long id) {
        db.writable(find(id).getProjectId());
        var current=releases.selectByIdForUpdate(id);
        if (current==null) throw StorageFailure.missingRelease();
        return current;
    }

    private VersionRelease find(long id) {
        var r=releases.selectById(MetadataAccess.id(id));
        if (r==null) throw StorageFailure.missingRelease();
        return r;
    }

    private List<File> files(long id) {
        return links.selectList(id).stream().map(File::of).toList();
    }

    private View view(VersionRelease r) {
        return new View(r.getId(),r.getReleaseNo(),ReleaseRequest.of(r,files(r.getId())),r.getStatus(),r.getPublishTime());
    }

    private void available(VersionRelease r,File f) {
        var file=db.files.selectById(f.fileId());
        if (file==null || !r.getProjectId().equals(file.getProjectId()) || file.getStatus()!=FileStatus.AVAILABLE)
            throw StorageFailure.releaseConflict();
    }

    private void sync(VersionRelease r,List<File> desired) {
        var remaining=new HashMap<Role,File>();
        for (var f:desired) remaining.put(new Role(f.fileId(),f.fileRole()),f);
        for (var link:links.selectList(r.getId())) {
            var requested=remaining.remove(new Role(link.getFileId(),link.getFileRole()));
            if (requested==null) {
                checked(links.unlink(r.getProjectId(),r.getId(),link.getFileId(),link.getFileRole(),MetadataAccess.actor()));
            } else if (r.getStatus()==ReleaseStatus.DRAFT) {
                available(r,requested);
                link.setSortOrder(requested.sortOrder());
                link.setRequiredFlag(requested.requiredFlag());
                link.setUpdatedBy(MetadataAccess.actor());
                checked(links.update(link));
            }
        }
        for (var f:remaining.values()) {
            var link=new VersionReleaseFile();
            link.setReleaseId(r.getId());
            link.setProjectId(r.getProjectId());
            link.setFileId(f.fileId());
            link.setFileRole(f.fileRole());
            link.setSortOrder(f.sortOrder());
            link.setRequiredFlag(f.requiredFlag());
            link.setCreatedBy(MetadataAccess.actor());
            checked(links.insert(link));
        }
    }

    private static void validate(ReleaseRequest r,boolean requirePrimary) {
        if (!text(r.platform(),16) || !text(r.channel(),32) || !text(r.version(),32) ||
                (!"package".equals(r.releaseType()) && !"hot".equals(r.releaseType())) ||
                (r.minVersion()!=null && r.minVersion().length()>32) || (r.title()!=null && r.title().length()>128)
                || r.files()==null) throw StorageFailure.invalidRelease();
        var primary="package".equals(r.releaseType())?FileRole.PACKAGE:FileRole.MANIFEST;
        int count=0;
        Set<Role> unique=new HashSet<>();
        for (var f:r.files()) {
            if (f==null || f.fileId()==null || f.fileId()<1 || f.fileRole()==null || f.sortOrder()==null ||
                    f.requiredFlag()==null || !unique.add(new Role(f.fileId(),f.fileRole()))) throw StorageFailure.invalidRelease();
            if (f.fileRole()==primary) count++;
            else if (f.fileRole()==FileRole.PACKAGE || f.fileRole()==FileRole.MANIFEST) throw StorageFailure.invalidRelease();
        }
        if (requirePrimary && count!=1) throw StorageFailure.invalidRelease();
    }

    private static boolean text(String s,int limit) { return s!=null && !s.isBlank() && s.length()<=limit; }
    private static void checked(int rows) { if (rows<1) throw StorageFailure.releaseConflict(); }
}
