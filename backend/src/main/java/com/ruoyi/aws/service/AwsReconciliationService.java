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

    AwsReconciliationService(MaintenanceJournal journal,UploadRecovery uploads,ReleaseCacheEvictions evictions,
            S3ObjectGateway gateway,JdbcTemplate jdbc,StorageProjectMapper projects,AwsStorageConfigMapper configs,
            ProjectManagementMapper management,FileObjectMapper files,ObjectMapper json) {
        this.journal=journal; this.uploads=uploads; this.evictions=evictions; this.gateway=gateway;
        this.jdbc=jdbc; this.projects=projects; this.configs=configs; this.management=management; this.files=files; this.json=json;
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
        return new ReconciliationSummary(sessions,checks,scans);
    }

    public RetrySummary retryDueOperations(Instant now,int limit) {
        int bound=bound(now,limit);
        int cache=evictions.retry(now,bound);
        return new RetrySummary(cache,journal.run(Kind.FILE_PURGE,now,bound-cache,this::purge));
    }

    public PurgeSummary purgeEligible(Instant now,int limit) {
        int bound=bound(now,limit);
        seed(Kind.FILE_PURGE,now,bound);
        return new PurgeSummary(journal.run(Kind.FILE_PURGE,now,bound,this::purge));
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
        if (file.getOrigin()==FileOrigin.S3) gateway.purgePublished(file.getId(),batch,ACTOR);
        else journal.tx.executeWithoutResult(status->{
            var project=projects.selectByIdForUpdate(claim.project());
            if (project.getStatus()!=EnabledStatus.ENABLED || management.frozen(project.getId())) throw StorageFailure.projectConflict();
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

    private Outcome inspect(Claim claim,Instant cutoff,Instant now,boolean scan) {
        return journal.tx.execute(status->{
            var project=projects.selectByIdForUpdate(claim.project());
            if (project.getStatus()!=EnabledStatus.ENABLED || management.frozen(project.getId()))
                return later(now,claim.result().isNull()?null:claim.result().toString(),60);
            var config=configs.selectByIdForUpdate(project.getStorageConfigId());
            if (config.getStatus()!=EnabledStatus.ENABLED) return later(now,null,3600);
            if(scan) return scan(claim,project,config,cutoff,now);
            var file=files.selectByIdForUpdate(claim.business());
            if(file==null || file.getStatus()==FileStatus.DELETED || file.getOrigin()!=FileOrigin.S3) return Outcome.finished();
            if(file.getStatus()==FileStatus.AVAILABLE && Objects.equals(file.getStorageConfigId(),config.getId())
                    && Boolean.TRUE.equals(jdbc.queryForObject("SELECT updated_at<=FROM_UNIXTIME(?) FROM tb_file_object WHERE id=?",
                            Boolean.class,epoch(cutoff),file.getId())) && !gateway.recordedObjectExists(config,file)) {
                MetadataAccess.changed(files.markFailed(project.getId(),file.getId(),FailureKind.RECONCILIATION,ACTOR));
                return Outcome.review("Published object is missing");
            }
            return later(now,null,86400);
        });
    }

    private Outcome scan(Claim claim,StorageProject project,AwsStorageConfig config,Instant cutoff,Instant now) {
        var cursor=claim.result();
        String token=cursor.path("binding").asLong(-1)==project.getBindingVersion()
                && cursor.path("configVersion").asLong(-1)==config.getConfigVersion()?cursor.path("token").asText(null):null;
        String root=project.getRootPrefix();
        var page=gateway.inventoryPage(config,root,token);
        for (var object:page.objects()) {
            if (object.modifiedAt()==null || object.modifiedAt().isAfter(cutoff)) continue;
            if (!object.key().startsWith(root+"/objects/") && !object.key().startsWith(root+"/.file-center/published/")) continue;
            if (!known(config.getId(),object.key()))
                journal.orphan(project.getId(),config.getId(),project.getBindingVersion(),object.key());
        }
        var next=page.nextToken();
        return later(now,next==null?null:json.createObjectNode().put("binding",project.getBindingVersion())
                .put("configVersion",config.getConfigVersion()).put("token",next).toString(),next==null?86400:1);
    }

    private boolean known(long config,String key) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_file_object WHERE storage_config_id=?
                    AND (BINARY object_key=BINARY ? OR BINARY published_object_key=BINARY ? OR BINARY physical_object_key=BINARY ?))
                    OR EXISTS(SELECT 1 FROM tb_file_publication_location WHERE storage_config_id=?
                    AND (BINARY physical_key=BINARY ? OR BINARY read_key=BINARY ?))
                """,Boolean.class,config,key,key,key,config,key,key));
    }

    private static Outcome later(Instant now,String cursor,long delay) {
        return new Outcome("SUCCEEDED",null,cursor,now.plusSeconds(delay));
    }
}
