package com.ruoyi.aws.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class DownloadAccess {
    record Scope(long projectId,String merchant) {}
    private final JdbcTemplate jdbc;

    DownloadAccess(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    void lockProject(long projectId) {
        // Take this lock before MySQL can evaluate or materialize the release-membership subquery.
        var rows=jdbc.queryForList("SELECT id FROM tb_storage_project WHERE id=? FOR SHARE",Long.class,projectId);
        if (rows.isEmpty()) throw StorageFailure.downloadForbidden();
    }

    Scope scope(long file,Long release,boolean lock) {
        String query="""
                SELECT p.id,p.merchant_no FROM tb_file_object f
                JOIN tb_storage_project p ON p.id=f.project_id AND p.storage_config_id=f.storage_config_id
                JOIN tb_version_merchant m ON m.merchant_no=p.merchant_no
                JOIN tb_aws_storage_config c ON c.id=p.storage_config_id
                WHERE f.id=? AND f.status='AVAILABLE' AND p.status='ENABLED' AND m.status=1 AND m.del_flag='0'
                  AND (f.origin='EXTERNAL' OR c.status='ENABLED')
                  AND (? IS NULL OR EXISTS (
                    SELECT 1 FROM tb_version_release_file rf JOIN tb_version_release r ON r.id=rf.release_id
                    WHERE rf.release_id=? AND rf.file_id=f.id AND rf.project_id=p.id AND rf.active
                      AND r.project_id=p.id AND r.merchant_no=p.merchant_no AND r.status='PUBLISHED'))
                """;
        // All file and release mutations acquire the project write lock.
        var rows=jdbc.query(query+(lock?" FOR SHARE":""),(rs,n)->new Scope(rs.getLong(1),rs.getString(2)),file,release,release);
        return rows.isEmpty()?null:rows.getFirst();
    }
}
