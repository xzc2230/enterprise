package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.*;
import com.ruoyi.aws.mapper.*;
import com.ruoyi.aws.storage.S3ObjectGateway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.Objects;
import static com.ruoyi.aws.domain.AwsValues.*;
import static com.ruoyi.aws.service.MaintenanceJournal.*;

/** Coordinates the existing publication, upload and cache recovery engines. */
@Service
public class AwsReconciliationService {
    private static final int BATCH=32;
    private final MaintenanceJournal journal;
    private final UploadRecovery uploads;
    private final ReleaseCacheEvictions evictions;
    private final S3ObjectGateway gateway;
    private final JdbcTemplate jdbc;
    private final StorageProjectMapper projects;
    private final AwsStorageConfigMapper configs;
    private final ProjectManagementMapper management;
    private final FileObjectMapper files;
    private final ObjectMapper json;
    private final FolderMaintenance folders;

    AwsReconciliationService(MaintenanceJournal journal,UploadRecovery uploads,ReleaseCacheEvictions evictions,
            S3ObjectGateway gateway,JdbcTemplate jdbc,StorageProjectMapper projects,AwsStorageConfigMapper configs,
            ProjectManagementMapper management,FileObjectMapper files,ObjectMapper json,FolderMaintenance folders) {
        this.journal=journal; this.uploads=uploads; this.evictions=evictions; this.gateway=gateway;
        this.jdbc=jdbc; this.projects=projects; this.configs=configs; this.management=management; this.files=files; this.json=json; this.folders=folders;
    }

    public record ReconciliationSummary(int uploadSessions,int fileChecks,int inventoryPages) {}
    public record RetrySummary(int cacheTasks,int purgeTasks) {}
    public record PurgeSummary(int processed) {}

    public ReconciliationSummary reconcileUploading(Instant cutoff) {
        Objects.requireNonNull(cutoff);
        int sessions=uploads.recover(cutoff);
        Instant now=Instant.now();
        seed(Kind.OBJECT_CHECK,cutoff,BATCH);
        seed(Kind.OBJECT_SCAN,cutoff,BATCH);
        int checks=journal.run(Kind.OBJECT_CHECK,now,BATCH,claim->inspect(claim,cutoff,now,false));
        int scans=journal.run(Kind.OBJECT_SCAN,now,BATCH,claim->inspect(claim,cutoff,now,true));
        folders.repairPaths(BATCH);
        return new ReconciliationSummary(sessions,checks,scans);
    }

    public RetrySummary retryDueOperations(Instant now,int limit) {
        int bound=bound(now,limit);
        int cache=evictions.retry(now,bound);
        int processed=journal.run(Kind.FILE_PURGE,now,bound-cache,this::purge);
        folders.purge(now,bound-cache-processed,true);
        return new RetrySummary(cache,processed);
    }

    public PurgeSummary purgeEligible(Instant now,int limit) {
        int bound=bound(now,limit);
        seed(Kind.FILE_PURGE,now,bound);
        int filesProcessed=journal.run(Kind.FILE_PURGE,now,bound,this::purge);
        return new PurgeSummary(filesProcessed+folders.purge(now,bound-filesProcessed,false));
    }

    private static int bound(Instant now,int limit) {
        Objects.requireNonNull(now);
        if(limit<0) throw new IllegalArgumentException("Negative batch limit");
        return Math.min(limit,BATCH);
    }

    private void seed(Kind kind,Instant cutoff,int bound) {
        for(var target:journal.findNew(kind,cutoff,bound)) {
            journal.tx.executeWithoutResult(status->{
                if (!journal.lockProject(target.project()) || management.frozen(target.project())) return;
                if (kind==Kind.FILE_PURGE) {
                    var file=files.selectByIdForUpdate(target.business());
                    if (!Objects.equals(file.getRecycleBatchId(),target.batch()) || !Boolean.TRUE.equals(jdbc.queryForObject("""
                            SELECT purge_after<=FROM_UNIXTIME(?) AND recycled_at+INTERVAL 30 DAY<=FROM_UNIXTIME(?)
                            FROM tb_file_object WHERE id=?
                            """,Boolean.class,epoch(cutoff),epoch(cutoff),file.getId()))) return;
                    if(file.getStatus()!=FileStatus.DELETING &&
                            files.beginPurge(target.project(),target.business(),target.batch(),file.getPurgeAfter(),ACTOR)!=1) return;
                }
                journal.enqueue(kind,target);
            });
        }
    }

    private Outcome purge(Claim claim) {
        long batch=claim.payload().path("batch").asLong();
        var file=files.selectById(claim.business());
        if (file==null || !Objects.equals(file.getRecycleBatchId(),batch)) return Outcome.review("Recycle batch mismatch");
        if (file.getStatus()==FileStatus.DELETED) return Outcome.finished();
        if (file.getOrigin()==FileOrigin.S3) gateway.purgePublished(file.getId(),batch,ACTOR,
                pin->journal.pin(claim,pin),()->journal.fence(claim));
        else journal.tx.executeWithoutResult(status->{
            var project=projects.selectByIdForUpdate(claim.project());
            if (project.getStatus()!=EnabledStatus.ENABLED || management.frozen(project.getId())) throw StorageFailure.projectConflict();
            journal.fence(claim);
            if (hasReference(project.getId(),file.getId())) throw new S3ObjectGateway.UnprovenVersion();
            MetadataAccess.changed(files.finalizeDeletion(project.getId(),file.getId(),batch,ACTOR));
        });
        return Outcome.finished();
    }

    private boolean hasReference(long project,long file) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_version_release_file WHERE project_id=? AND file_id=? AND active)
                """,Boolean.class,project,file));
    }

    private record Observation(StorageProject project,AwsStorageConfig config,FileObject file,
                               com.fasterxml.jackson.databind.JsonNode identity,boolean eligible) {}

    private Observation observe(Claim claim,Instant cutoff,boolean scan) {
        var project=projects.selectByIdForUpdate(claim.project());
        var config=configs.selectByIdForUpdate(project.getStorageConfigId());
        var file=scan?null:files.selectByIdForUpdate(claim.business());
        var identity=json.createObjectNode().put("project",project.getId()).put("binding",project.getBindingVersion())
                .put("config",config.getId()).put("configVersion",config.getConfigVersion())
                .put("root",project.getRootPrefix()).put("route",configs.routeIdentity(config.getId()));
        boolean eligible=project.getStatus()==EnabledStatus.ENABLED && config.getStatus()==EnabledStatus.ENABLED
                && !management.frozen(project.getId());
        if (!scan) {
            eligible=eligible && file!=null && file.getStatus()==FileStatus.AVAILABLE && file.getOrigin()==FileOrigin.S3
                    && Objects.equals(file.getStorageConfigId(),config.getId()) && Boolean.TRUE.equals(jdbc.queryForObject(
                            "SELECT updated_at<=FROM_UNIXTIME(?) FROM tb_file_object WHERE id=?",Boolean.class,epoch(cutoff),file.getId()));
            if(file!=null) identity.put("file",file.getId()).put("key",file.readKey()).put("version",file.getObjectVersionId())
                    .put("etag",file.getEtag()).put("status",file.getStatus().name());
        }
        return new Observation(project,config,file,identity,eligible);
    }

    private Outcome inspect(Claim claim,Instant cutoff,Instant now,boolean scan) {
        var saved=journal.tx.execute(status->{
            var observation=observe(claim,cutoff,scan);
            journal.pin(claim,observation.identity);
            return observation;
        });
        if (!saved.eligible) return later(now,null,3600);
        var page=scan?gateway.inventoryPage(saved.config,saved.project.getRootPrefix(),token(claim,saved)):null;
        boolean missing=!scan && !exists(saved.config,saved.file);
        return journal.tx.execute(status->{
            var current=observe(claim,cutoff,scan);
            journal.fence(claim);
            if (!current.eligible || !saved.identity.equals(current.identity)) return later(now,null,1);
            if (scan) return journal.finish(claim,scan(current.project,current.config,page,cutoff,now));
            if (missing) {
                MetadataAccess.changed(files.markFailed(current.project.getId(),current.file.getId(),FailureKind.RECONCILIATION,ACTOR));
                return journal.finish(claim,Outcome.review("Published object generation is missing"));
            }
            return later(now,null,86400);
        });
    }

    private boolean exists(AwsStorageConfig config,FileObject file) {
        try { return gateway.recordedObjectExists(config,file); }
        catch (software.amazon.awssdk.services.s3.model.S3Exception failure) {
            if (failure.statusCode()==412 && file.getEtag()!=null && !S3ObjectGateway.immutableVersion(file.getObjectVersionId()))
                return false;
            throw failure;
        }
    }

    private static String token(Claim claim,Observation observed) {
        var cursor=claim.result();
        return cursor.path("binding").asLong(-1)==observed.project.getBindingVersion()
                && cursor.path("configVersion").asLong(-1)==observed.config.getConfigVersion()?cursor.path("token").asText(null):null;
    }

    private Outcome scan(StorageProject project,AwsStorageConfig config,S3ObjectGateway.InventoryPage page,Instant cutoff,Instant now) {
        String root=project.getRootPrefix();
        for (var object:page.objects()) {
            if (object.modifiedAt()==null || object.modifiedAt().isAfter(cutoff)) continue;
            if (!object.key().startsWith(root+"/objects/") && !object.key().startsWith(root+"/.file-center/published/")) continue;
            if (!known(project,config.getId(),object))
                journal.orphan(project.getId(),config.getId(),project.getBindingVersion(),object);
        }
        var next=page.nextToken();
        return later(now,next==null?null:json.createObjectNode().put("binding",project.getBindingVersion())
                .put("configVersion",config.getConfigVersion()).put("token",next).toString(),next==null?86400:1);
    }

    private boolean known(StorageProject project,long config,S3ObjectGateway.InventoryObject object) {
        String key=object.key();
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_file_object WHERE storage_config_id=? AND origin='S3'
                    AND status IN ('UPLOADING','AVAILABLE','RECYCLED','DELETING')
                    AND (BINARY COALESCE(physical_object_key,object_key)=BINARY ? OR BINARY COALESCE(published_object_key,object_key)=BINARY ?))
                    OR EXISTS(SELECT 1 FROM tb_file_publication_location l JOIN tb_file_object f ON f.id=l.file_id
                      WHERE f.status<>'DELETED' AND l.status IN ('PLANNED','READY') AND l.cleanup_scope<>'REFERENCE'
                        AND ((l.storage_config_id=? AND BINARY l.read_key=BINARY ?)
                        OR (IF(l.purpose='STAGE',l.source_storage_config_id,l.storage_config_id)=?
                            AND (l.cleanup_scope='FILE_CONTENT' OR l.purpose='STAGE') AND BINARY l.physical_key=BINARY ?)))
                    OR EXISTS(SELECT 1 FROM tb_zip_import z
                      WHERE z.project_id=? AND z.storage_config_id=? AND z.binding_version=?
                        AND ((z.cleaned=FALSE AND BINARY z.source_key=BINARY ?)
                          OR ((z.status IN ('QUEUED','RUNNING','RETRY') OR (z.status='FAILED' AND z.retryable)
                                OR (z.status='SUCCEEDED' AND ?))
                            AND (BINARY LEFT(?,CHAR_LENGTH(z.target_prefix))=BINARY z.target_prefix
                              OR LOCATE(BINARY CONCAT(?,'/.file-center/published/zip-import/',z.id,'/'),BINARY ?)=1))))
                """,Boolean.class,config,key,key,config,key,config,key,project.getId(),config,project.getBindingVersion(),key,
                key.endsWith("/") && Long.valueOf(0).equals(object.size()),key,project.getRootPrefix(),key));
    }

    private static Outcome later(Instant now,String cursor,long delay) {
        return new Outcome("SUCCEEDED",null,cursor,now.plusSeconds(delay));
    }
}
