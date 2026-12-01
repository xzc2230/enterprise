package com.ruoyi.aws.service;

import com.ruoyi.aws.mapper.FileFolderMapper;
import com.ruoyi.aws.mapper.ProjectManagementMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class FolderMaintenance {
    private record Candidate(long project,long id) {}
    private static final String WRITABLE="""
            p.status='ENABLED' AND NOT EXISTS (SELECT 1 FROM tb_file_operation_task t WHERE t.project_id=p.id
                AND t.task_type='STORAGE_MIGRATE' AND t.status='RUNNING'
                AND (t.lease_until>CURRENT_TIMESTAMP(6) OR t.result->>'$.verified'='true'))
            """;
    private static final String ELIGIBLE="""
            f.parent_id IS NOT NULL AND f.status='RECYCLED' AND f.recycle_batch_id IS NOT NULL
            AND f.purge_after<=FROM_UNIXTIME(?) AND f.recycled_at+INTERVAL 30 DAY<=FROM_UNIXTIME(?)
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
            """;
    private final JdbcTemplate db;
    private final MaintenanceJournal journal;
    private final ProjectManagementMapper management;
    private final FileFolderMapper folders;
    FolderMaintenance(JdbcTemplate db,MaintenanceJournal journal,ProjectManagementMapper management,FileFolderMapper folders) {
        this.db=db; this.journal=journal; this.management=management; this.folders=folders;
    }

    int purge(Instant now,int limit) {
        var time=MaintenanceJournal.epoch(now);
        int count=0;
        for (int round=0;round<limit && count<limit;round++) {
            var candidates=db.query("SELECT p.id,f.id FROM tb_file_folder f JOIN tb_storage_project p ON p.id=f.project_id WHERE "
                    +WRITABLE+" AND "+ELIGIBLE+" ORDER BY f.purge_after,f.id LIMIT ?",
                    (rs,i)->new Candidate(rs.getLong(1),rs.getLong(2)),time,time,limit-count);
            int before=count;
            for (var row:candidates) if (Boolean.TRUE.equals(journal.tx.execute(status->{
                if (!journal.lockProject(row.project) || management.frozen(row.project)) return false;
                if (db.queryForList("SELECT f.id FROM tb_file_folder f WHERE f.project_id=? AND f.id=? AND "+ELIGIBLE+" FOR UPDATE",
                        Long.class,row.project,row.id,time,time).isEmpty()) return false;
                return db.update("UPDATE tb_file_folder SET status='DELETED',updated_by=? WHERE id=?",MaintenanceJournal.ACTOR,row.id)==1;
            }))) count++;
            if (before==count) break;
        }
        return count;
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
