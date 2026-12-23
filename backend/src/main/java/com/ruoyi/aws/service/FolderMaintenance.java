package com.ruoyi.aws.service;

import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.mapper.FileFolderMapper;
import com.ruoyi.aws.mapper.ProjectManagementMapper;
import com.ruoyi.aws.mapper.StorageProjectMapper;
import com.ruoyi.aws.storage.S3ObjectGateway;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class FolderMaintenance {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(FolderMaintenance.class);
    private record Candidate(long project,long id) {}
    private static final String WRITABLE="""
            p.status='ENABLED' AND NOT EXISTS (SELECT 1 FROM tb_file_operation_task t WHERE t.project_id=p.id
                AND t.task_type='STORAGE_MIGRATE' AND t.status='RUNNING'
                AND (t.lease_until>CURRENT_TIMESTAMP(6) OR t.result->>'$.verified'='true'))
            """;
    private static final String PERMANENT="""
            EXISTS (SELECT 1 FROM tb_file_operation_task t WHERE t.id=f.recycle_batch_id
                AND t.project_id=f.project_id AND t.operation='PERMANENT_DELETE_FOLDER')
            """;
    private static final String ELIGIBLE="""
            f.parent_id IS NOT NULL AND f.status='RECYCLED' AND f.recycle_batch_id IS NOT NULL
            AND f.purge_after<=FROM_UNIXTIME(?) AND (f.recycled_at+INTERVAL 30 DAY<=FROM_UNIXTIME(?) OR %s)
            AND NOT EXISTS (SELECT 1 FROM tb_file_folder child WHERE child.project_id=f.project_id AND child.parent_id=f.id AND child.status<>'DELETED')
            AND NOT EXISTS (SELECT 1 FROM tb_file_object file WHERE file.project_id=f.project_id AND file.folder_id=f.id
                AND file.status<>'DELETED' AND NOT (
                    file.status='FAILED' AND file.origin='S3' AND (file.failure_kind <=> 'UPLOAD')
                    AND file.etag IS NULL AND file.object_version_id IS NULL AND file.published_object_key IS NULL
                    AND file.physical_object_key IS NULL AND file.physical_version IS NULL AND file.physical_etag IS NULL
                    AND EXISTS (SELECT 1 FROM tb_file_operation_task u WHERE u.project_id=file.project_id AND u.business_id=file.id
                        AND u.task_type='UPLOAD_INIT' AND u.operation='UPLOAD_INIT'
                        HAVING COUNT(*)>0 AND COUNT(*)=SUM(CASE
                            WHEN u.status='SUCCEEDED' AND u.result->>'$.stage'='ABORTED' AND u.result->'$.nativeResponse' IS NULL
                                AND COALESCE(u.result->>'$.completionWitness','false')='false' THEN 1
                            WHEN u.result->>'$.stage'='FAILED' AND (u.status='SUCCEEDED' OR
                                (u.status='ALERT' AND u.result->>'$.dependencyAlert'='true')) THEN 1 ELSE 0 END))
                    AND NOT EXISTS (SELECT 1 FROM tb_file_operation_task deletion WHERE deletion.project_id=file.project_id
                        AND deletion.business_id=file.id AND deletion.task_type='FILE_PURGE' AND deletion.status<>'SUCCEEDED')
                    AND NOT EXISTS (SELECT 1 FROM tb_file_publication_location l WHERE l.file_id=file.id
                        AND l.cleanup_scope<>'REFERENCE' AND l.status<>'CLEANED')
                ))
            """.formatted(PERMANENT);
    private final JdbcTemplate db;
    private final MaintenanceJournal journal;
    private final ProjectManagementMapper management;
    private final FileFolderMapper folders;
    private final StorageProjectMapper projects;
    private final AwsStorageConfigMapper configs;
    private final FolderStoragePaths paths;
    private final S3ObjectGateway storage;

    FolderMaintenance(JdbcTemplate db,MaintenanceJournal journal,ProjectManagementMapper management,FileFolderMapper folders,
                      StorageProjectMapper projects,AwsStorageConfigMapper configs,FolderStoragePaths paths,S3ObjectGateway storage) {
        this.db=db; this.journal=journal; this.management=management; this.folders=folders;
        this.projects=projects; this.configs=configs; this.paths=paths; this.storage=storage;
    }

    int purge(Instant now,int limit,boolean permanentOnly) {
        var time=MaintenanceJournal.epoch(now);
        String eligible=ELIGIBLE+(permanentOnly ? " AND "+PERMANENT : "");
        int count=0;
        for (int round=0;round<limit && count<limit;round++) {
            var candidates=db.query("SELECT p.id,f.id FROM tb_file_folder f JOIN tb_storage_project p ON p.id=f.project_id WHERE "
                    +WRITABLE+" AND "+eligible+" ORDER BY f.purge_after,f.id LIMIT ?",
                    (rs,i)->new Candidate(rs.getLong(1),rs.getLong(2)),time,time,limit-count);
            int before=count;
            for (var row:candidates) {
                try {
                    if (Boolean.TRUE.equals(journal.tx.execute(status->{
                        if (!journal.lockProject(row.project) || management.frozen(row.project)) return false;
                        if (db.queryForList("SELECT f.id FROM tb_file_folder f WHERE f.project_id=? AND f.id=? AND "+eligible+" FOR UPDATE",
                                Long.class,row.project,row.id,time,time).isEmpty()) return false;
                        removeMarker(row);
                        return db.update("UPDATE tb_file_folder SET status='DELETED',updated_by=? WHERE id=?",MaintenanceJournal.ACTOR,row.id)==1;
                    }))) count++;
                } catch (RuntimeException failure) {
                    LOG.warn("S3 directory cleanup is pending for project={} directory={} reason={}",row.project,row.id,
                            failure.getClass().getSimpleName());
                }
            }
            if (before==count) break;
        }
        return count;
    }

    private void removeMarker(Candidate row) {
        var project=projects.selectById(row.project);
        var folder=folders.selectByIdForUpdate(row.id);
        String marker=folder.getS3MarkerKey();
        if (marker==null) {
            var legacy=db.queryForList("SELECT s3_prefix FROM tb_file_folder WHERE id=? AND s3_prefix IS NOT NULL",String.class,row.id);
            String prefix=legacy.isEmpty() ? paths.retainedPrefix(row.project,folder) : legacy.getFirst();
            marker=FolderStoragePaths.fullKey(project,prefix);
        }
        String displayPath=FolderStoragePaths.markerDisplayPath(project.getRootPrefix(),marker);
        long configId=folder.getS3MarkerConfigId()==null ? project.getStorageConfigId() : folder.getS3MarkerConfigId();
        // Recreating or restoring a folder may reclaim the marker before the worker runs.
        if (Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_file_folder
                    WHERE project_id=? AND status='ACTIVE' AND (
                        (s3_marker_config_id=? AND s3_marker_key=?) OR
                        (?=? AND BINARY path_cache=BINARY ?)))
                """,Boolean.class,row.project,configId,marker,configId,project.getStorageConfigId(),displayPath))) return;
        var config=configs.selectByIdForUpdate(configId);
        if (config==null || config.getStatus()!=com.ruoyi.aws.domain.AwsValues.EnabledStatus.ENABLED)
            throw StorageFailure.metadataConflict();
        storage.removeFolderMarker(config,marker);
    }

    void repairPaths(int limit) {
        var candidates=db.query("""
                SELECT f.project_id,f.id FROM tb_file_folder f JOIN tb_storage_project p ON p.id=f.project_id
                LEFT JOIN tb_file_folder parent ON parent.project_id=f.project_id AND parent.id=f.parent_id
                WHERE f.status<>'DELETED' AND ((f.parent_id IS NULL AND (BINARY f.path_cache<>BINARY '/' OR f.depth<>0))
                  OR (parent.id IS NOT NULL AND (f.depth<>parent.depth+1 OR BINARY f.path_cache<>
                      BINARY CONCAT(IF(parent.parent_id IS NULL,'',parent.path_cache),'/',f.folder_name)))) AND
                """+WRITABLE+" ORDER BY f.id LIMIT ?",(rs,i)->new Candidate(rs.getLong(1),rs.getLong(2)),limit);
        for (var row:candidates) journal.tx.executeWithoutResult(status->{
            if (!journal.lockProject(row.project) || management.frozen(row.project)) return;
            var folder=folders.selectByIdForUpdate(row.id);
            if(folder==null || folder.getStatus()==com.ruoyi.aws.domain.AwsValues.FolderStatus.DELETED) return;
            var segments=new ArrayDeque<String>();
            var seen=new HashSet<Long>();
            var ancestor=folder;
            while(ancestor.getParentId()!=null) {
                if (!seen.add(ancestor.getId())) return;
                segments.addFirst(ancestor.getFolderName());
                ancestor=folders.selectById(ancestor.getParentId());
                if (ancestor==null || ancestor.getProjectId()!=row.project) return;
            }
            String path="/"+String.join("/",segments);
            if (path.getBytes(StandardCharsets.UTF_8).length>65535) return;
            if (!path.equals(folder.getPathCache()) || folder.getDepth()!=segments.size())
                db.update("UPDATE tb_file_folder SET path_cache=?,depth=?,updated_by=? WHERE id=?",
                        path,segments.size(),MaintenanceJournal.ACTOR,row.id);
        });
    }
}
