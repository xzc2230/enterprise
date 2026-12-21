package com.ruoyi.aws.service;

import com.ruoyi.aws.storage.S3ObjectGateway;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class DownloadAccess {
    record Scope(long projectId,String merchant) {}
    record StoredLocation(long id,String displayName,String bucket,String key,String versionId,boolean snapshot) {
        boolean needsPublication() { return !snapshot && !S3ObjectGateway.immutableVersion(versionId); }
    }

    private static final String DOWNLOADABLE_FILES = """
            FROM tb_file_object f
            JOIN tb_storage_project p ON p.id=f.project_id AND p.storage_config_id=f.storage_config_id
            JOIN tb_version_merchant m ON m.merchant_no=p.merchant_no
            JOIN tb_aws_storage_config c ON c.id=p.storage_config_id
            WHERE f.status='AVAILABLE' AND p.status='ENABLED' AND m.status=1 AND m.del_flag='0'
              AND (f.origin='EXTERNAL' OR c.status='ENABLED')
            """;
    private final JdbcTemplate jdbc;

    DownloadAccess(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    void lockProject(long projectId) {
        // Take this lock before MySQL can evaluate or materialize the release-membership subquery.
        var rows=jdbc.queryForList("SELECT id FROM tb_storage_project WHERE id=? FOR SHARE",Long.class,projectId);
        if (rows.isEmpty()) throw StorageFailure.downloadForbidden();
    }

    Scope scope(long file,Long release,boolean lock) {
        String query="SELECT p.id,p.merchant_no "+DOWNLOADABLE_FILES+"""
                  AND f.id=?
                  AND (? IS NULL OR EXISTS (
                    SELECT 1 FROM tb_version_release_file rf JOIN tb_version_release r ON r.id=rf.release_id
                    WHERE rf.release_id=? AND rf.file_id=f.id AND rf.project_id=p.id AND rf.active
                      AND r.project_id=p.id AND r.merchant_no=p.merchant_no AND r.status='PUBLISHED'))
                """;
        // All file and release mutations acquire the project write lock.
        var rows=jdbc.query(query+(lock?" FOR SHARE":""),(rs,n)->new Scope(rs.getLong(1),rs.getString(2)),file,release,release);
        return rows.isEmpty()?null:rows.getFirst();
    }

    List<StoredLocation> directoryLocations(long project,long folder,long afterId,int limit) {
        return jdbc.query("""
                SELECT f.id,f.display_name,c.bucket,COALESCE(f.published_object_key,f.object_key) AS read_key,
                       f.object_version_id,f.published_object_key IS NOT NULL AS snapshot
                """+DOWNLOADABLE_FILES+"""
                  AND f.project_id=? AND f.folder_id=? AND f.origin='S3' AND f.id>?
                ORDER BY f.id LIMIT ?
                """,(rs,n)->new StoredLocation(rs.getLong("id"),rs.getString("display_name"),rs.getString("bucket"),
                rs.getString("read_key"),rs.getString("object_version_id"),rs.getBoolean("snapshot")),project,folder,afterId,limit);
    }
}
