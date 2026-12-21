package com.ruoyi.aws.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;

/** Database-only removal. The caller locks the storage configuration and supplies the transaction. */
@Component
public class StorageConfigDataPurge {
    private final JdbcTemplate jdbc;
    private final ReleaseCacheEvictions cache;

    public StorageConfigDataPurge(JdbcTemplate jdbc, ReleaseCacheEvictions cache) {
        this.jdbc = jdbc;
        this.cache = cache;
    }

    public record Impact(long projects, long folders, long files, long releases, long bills) {}
    private record Project(long id, String merchant, String importCode) {}

    Impact impact(long config) {
        return jdbc.queryForObject("""
                SELECT (SELECT COUNT(*) FROM tb_storage_project WHERE storage_config_id=?) projects,
                       (SELECT COUNT(*) FROM tb_file_folder f JOIN tb_storage_project p ON p.id=f.project_id WHERE p.storage_config_id=?) folders,
                       (SELECT COUNT(*) FROM tb_file_object f JOIN tb_storage_project p ON p.id=f.project_id WHERE p.storage_config_id=?) files,
                       (SELECT COUNT(*) FROM tb_version_release r JOIN tb_storage_project p ON p.id=r.project_id WHERE p.storage_config_id=?) releases,
                       (SELECT COUNT(*) FROM tb_project_bill b JOIN tb_storage_project p ON p.id=b.project_id WHERE p.storage_config_id=?) bills
                """, (row, index) -> new Impact(row.getLong(1), row.getLong(2), row.getLong(3), row.getLong(4), row.getLong(5)),
                config, config, config, config, config);
    }

    void delete(long config, long user) {
        var projects = jdbc.query("""
                SELECT id,merchant_no,legacy_import_code FROM tb_storage_project
                WHERE storage_config_id=? ORDER BY id FOR UPDATE
                """, (row, index) -> new Project(row.getLong(1), row.getString(2), row.getString(3)), config);
        for (var project : projects) {
            requireProjectScope(project, user);
            rejectRunningWork(project.id());
        }
        rejectSharedHistory(config);

        var merchants = new LinkedHashSet<String>();
        for (var project : projects) {
            deleteProject(project);
            merchants.add(project.merchant());
        }
        jdbc.update("DELETE FROM tb_storage_probe_review WHERE storage_config_id=?", config);
        jdbc.update("DELETE FROM tb_file_cleanup_grant_verification WHERE storage_config_id=?", config);
        jdbc.update("DELETE FROM tb_file_cleanup_route WHERE storage_config_id=?", config);
        if (jdbc.update("DELETE FROM tb_aws_storage_config WHERE id=?", config) != 1) throw StorageFailure.conflict();
        merchants.forEach(cache::enqueueLegacyMerchant);
    }

    private void requireProjectScope(Project project, long user) {
        var merchantScope = jdbc.queryForList("""
                SELECT user_id FROM sys_user_merchant_scope WHERE user_id=? AND merchant_no=? FOR SHARE
                """, Long.class, user, project.merchant());
        if (!merchantScope.isEmpty()) return;
        var projectScope = jdbc.queryForList("""
                SELECT user_id FROM sys_user_project_scope WHERE user_id=? AND project_id=? FOR SHARE
                """, Long.class, user, project.id());
        if (projectScope.isEmpty()) throw StorageFailure.missing();
    }

    private void rejectRunningWork(long project) {
        boolean runningTask = !jdbc.queryForList("""
                SELECT id FROM tb_file_operation_task WHERE project_id=? AND status='RUNNING'
                  AND (lease_until IS NULL OR lease_until>CURRENT_TIMESTAMP(6)) FOR UPDATE
                """, Long.class, project).isEmpty();
        boolean runningMaintenance = !jdbc.queryForList("""
                SELECT l.file_id FROM tb_file_publication_location l JOIN tb_file_object f ON f.id=l.file_id
                WHERE f.project_id=? AND l.maintenance_until>CURRENT_TIMESTAMP(6) FOR UPDATE
                """, Long.class, project).isEmpty();
        if (runningTask || runningMaintenance) throw StorageFailure.deletionBusy();
    }

    private void rejectSharedHistory(long config) {
        boolean sharedFile = !jdbc.queryForList("""
                SELECT f.id FROM tb_file_object f JOIN tb_storage_project p ON p.id=f.project_id
                WHERE f.storage_config_id=? AND p.storage_config_id<>? LIMIT 1 FOR SHARE
                """, Long.class, config, config).isEmpty();
        boolean sharedLocation = !jdbc.queryForList("""
                SELECT f.id FROM tb_file_publication_location l JOIN tb_file_object f ON f.id=l.file_id
                JOIN tb_storage_project p ON p.id=f.project_id
                WHERE (l.storage_config_id=? OR l.source_storage_config_id=?) AND p.storage_config_id<>?
                LIMIT 1 FOR SHARE
                """, Long.class, config, config, config).isEmpty();
        boolean sharedChecksum = !jdbc.queryForList("""
                SELECT f.id FROM tb_file_checksum_receipt c JOIN tb_file_object f ON f.id=c.file_id
                JOIN tb_storage_project p ON p.id=f.project_id
                WHERE c.storage_config_id=? AND p.storage_config_id<>? LIMIT 1 FOR SHARE
                """, Long.class, config, config).isEmpty();
        if (sharedFile || sharedLocation || sharedChecksum) throw StorageFailure.deletionSharedHistory();
    }

    private void deleteProject(Project project) {
        long id = project.id();
        jdbc.update("DELETE FROM tb_download_record WHERE project_id=?", id);
        jdbc.update("DELETE FROM tb_version_release_audit WHERE project_id=?", id);
        jdbc.update("DELETE FROM tb_version_release_file WHERE project_id=?", id);
        deleteVersions(id);

        jdbc.update("""
                DELETE v FROM tb_file_migration_version v
                JOIN tb_file_object f ON f.id=v.file_id WHERE f.project_id=?
                """, id);
        jdbc.update("""
                DELETE l FROM tb_file_publication_location l
                JOIN tb_file_object f ON f.id=l.file_id WHERE f.project_id=?
                """, id);
        jdbc.update("""
                DELETE c FROM tb_file_checksum_receipt c
                JOIN tb_file_object f ON f.id=c.file_id WHERE f.project_id=?
                """, id);
        jdbc.update("DELETE FROM tb_file_object WHERE project_id=?", id);
        while (jdbc.update("""
                DELETE f FROM tb_file_folder f LEFT JOIN tb_file_folder child ON child.parent_id=f.id
                WHERE f.project_id=? AND child.id IS NULL
                """, id) > 0) {
            // MySQL enforces parent references immediately, so remove children before their parents.
        }
        deleteBilling(id);
        jdbc.update("DELETE FROM tb_file_operation_task WHERE project_id=?", id);
        jdbc.update("DELETE FROM sys_user_project_scope WHERE project_id=?", id);
        jdbc.update("DELETE FROM tb_storage_project WHERE id=?", id);
        if (project.importCode() != null) {
            jdbc.update("DELETE FROM tb_legacy_release_project_snapshot WHERE merchant_no=? AND project_code=?",
                    project.merchant(), project.importCode());
        }
    }

    private void deleteVersions(long project) {
        // Remove only old version rows mapped to this project's releases. Other legacy rows can be independent.
        jdbc.update("""
                DELETE c FROM tb_version_config c JOIN tb_version_config_api_id a ON a.legacy_config_id=c.id
                JOIN tb_version_release r ON r.id=a.release_id WHERE r.project_id=?
                """, project);
        jdbc.update("""
                DELETE c FROM tb_version_config c JOIN tb_legacy_release_import i ON i.config_id=c.id
                JOIN tb_version_release r ON r.id=i.release_id WHERE r.project_id=?
                """, project);
        jdbc.update("""
                DELETE a FROM tb_version_config_api_id a JOIN tb_version_release r ON r.id=a.release_id WHERE r.project_id=?
                """, project);
        jdbc.update("""
                DELETE i FROM tb_legacy_release_import i JOIN tb_version_release r ON r.id=i.release_id WHERE r.project_id=?
                """, project);
        List<String> snapshotKeys = jdbc.queryForList("""
                SELECT s.release_no FROM tb_legacy_release_snapshot s JOIN tb_version_release r
                ON r.id=s.release_id OR r.legacy_import_no=s.release_no WHERE r.project_id=?
                """, String.class, project);
        jdbc.update("DELETE FROM tb_version_release WHERE project_id=?", project);
        for (String key : snapshotKeys) jdbc.update("DELETE FROM tb_legacy_release_snapshot WHERE release_no=?", key);
    }

    private void deleteBilling(long project) {
        jdbc.update("""
                DELETE a FROM tb_aws_bill_audit a JOIN tb_project_bill b ON b.id=a.bill_id WHERE b.project_id=?
                """, project);
        while (jdbc.update("""
                DELETE d FROM tb_project_bill_detail d JOIN tb_project_bill b ON b.id=d.bill_id
                LEFT JOIN tb_project_bill_detail child ON child.source_detail_id=d.id
                WHERE b.project_id=? AND child.id IS NULL
                """, project) > 0) {
            // Adjustments can reference earlier bill lines.
        }
        jdbc.update("DELETE FROM tb_project_bill WHERE project_id=?", project);
        jdbc.update("DELETE FROM tb_aws_bill_work WHERE project_id=?", project);
        jdbc.update("DELETE FROM tb_usage_daily WHERE project_id=?", project);
    }
}
