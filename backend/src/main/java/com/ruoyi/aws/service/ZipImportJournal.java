package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.FileObject;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
final class ZipImportJournal {
    record Job(String id, long project, long parent, String version, long config, long binding, long configVersion,
               long owner, String prefix, String source, long size, String sha, String remote, String sourceVersion,
               String sourceEtag, String state, boolean retryable, long claim, int attempts,
               int files, int directories, int completed, String error, Long folder, Long manifest) {}

    record Entry(String path, String key, String readKey, String sha, long size, String type,
                 String version, String etag, Instant writtenAt, String readVersion, String readEtag, Instant readWrittenAt) {}

    private static final String DUE = """
            ((status IN ('QUEUED','RETRY') AND due_at<=CURRENT_TIMESTAMP(6)) OR
             (status='RUNNING' AND lease_until<=CURRENT_TIMESTAMP(6)))
            """;

    final JdbcTemplate sql;
    final TransactionTemplate tx;

    ZipImportJournal(JdbcTemplate sql, PlatformTransactionManager manager) {
        this.sql = sql;
        tx = new TransactionTemplate(manager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    Job get(String id, boolean lock) {
        return sql.query("SELECT * FROM tb_zip_import WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                ZipImportJournal::job, id).stream().findFirst().orElse(null);
    }

    List<Job> list(long project, long parent) {
        return sql.query("""
                SELECT * FROM tb_zip_import WHERE project_id=? AND parent_id=?
                ORDER BY created_at DESC,id DESC LIMIT 50
                """, ZipImportJournal::job, project, parent);
    }

    boolean reserved(long project, long parent, String name, String except) {
        return Boolean.TRUE.equals(sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM tb_zip_import WHERE project_id=? AND parent_id=? AND version_name=?
                  AND id<>? AND (status IN ('UPLOADING','QUEUED','RUNNING','RETRY') OR (status='FAILED' AND retryable)))
                """, Boolean.class, project, parent, name, except));
    }

    Job claim() {
        return tx.execute(status -> {
            var ids = sql.queryForList("SELECT id FROM tb_zip_import WHERE " + DUE +
                    " ORDER BY due_at,id LIMIT 1 FOR UPDATE SKIP LOCKED", String.class);
            if (ids.isEmpty()) return null;
            String id = ids.getFirst();
            MetadataAccess.changed(sql.update("""
                    UPDATE tb_zip_import SET status='RUNNING',claim_version=claim_version+1,attempts=attempts+1,
                        error_message=NULL,lease_until=CURRENT_TIMESTAMP(6)+INTERVAL 2 MINUTE WHERE id=?
                    """, id));
            return get(id, false);
        });
    }

    void renew(Job job) {
        fence(job, "lease_until=CURRENT_TIMESTAMP(6)+INTERVAL 2 MINUTE");
    }

    void fence(Job job, String changes, Object... values) {
        var args = java.util.Arrays.copyOf(values, values.length + 2);
        args[values.length] = job.id;
        args[values.length + 1] = job.claim;
        if (sql.update("UPDATE tb_zip_import SET " + changes +
                " WHERE id=? AND claim_version=? AND status='RUNNING' AND lease_until>CURRENT_TIMESTAMP(6)",
                args) != 1) throw new LeaseLost();
    }

    List<Entry> entries(Job job) {
        return sql.query("SELECT * FROM tb_zip_import_entry WHERE import_id=?", (rs, index) ->
                new Entry(rs.getString("relative_path"), rs.getString("physical_key"), rs.getString("read_key"),
                        rs.getString("sha256"), rs.getLong("bytes"), rs.getString("content_type"),
                        rs.getString("physical_version"), rs.getString("physical_etag"), instant(rs,"physical_written_at"),
                        rs.getString("read_version"), rs.getString("read_etag"), instant(rs,"read_written_at")), job.id);
    }

    void record(Job job, List<Entry> entries, boolean resources) {
        var rows = entries.stream().map(entry -> new Object[]{
                job.id, MetadataAccess.hash(entry.path), entry.path, entry.key, entry.readKey, entry.sha,
                entry.size, entry.type, entry.version, entry.etag, timestamp(entry.writtenAt),
                entry.readVersion, entry.readEtag, timestamp(entry.readWrittenAt)
        }).toList();
        tx.executeWithoutResult(status -> {
            fence(job, "lease_until=CURRENT_TIMESTAMP(6)+INTERVAL 2 MINUTE,completed_count=completed_count+?",
                    resources ? entries.size() : 0);
            MetadataBatch.insert(sql, """
                    INSERT INTO tb_zip_import_entry
                        (import_id,path_hash,relative_path,physical_key,read_key,sha256,bytes,content_type,
                         physical_version,physical_etag,physical_written_at,read_version,read_etag,read_written_at)
                    VALUES
                    """, "(?,?,?,?,?,?,?,?,?,?,?,?,?,?)", rows);
        });
    }

    void attachFiles(Job job, List<Entry> entries, List<FileObject> files) {
        var arguments = new ArrayList<Object>(3 * entries.size() + 1);
        var hashes = entries.stream().map(entry -> MetadataAccess.hash(entry.path)).toList();
        for (int i = 0; i < files.size(); i++) {
            arguments.add(hashes.get(i));
            arguments.add(files.get(i).getId());
        }
        arguments.add(job.id);
        arguments.addAll(hashes);
        String cases = " WHEN ? THEN ?".repeat(entries.size());
        String match = String.join(",", Collections.nCopies(entries.size(), "?"));
        if (sql.update("UPDATE tb_zip_import_entry SET file_id=CASE path_hash" + cases +
                " END WHERE import_id=? AND file_id IS NULL AND path_hash IN (" + match + ")",
                arguments.toArray()) != entries.size()) throw StorageFailure.metadataConflict();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static Timestamp timestamp(Instant instant) { return instant == null ? null : Timestamp.from(instant); }

    private static Job job(ResultSet rs, int row) throws SQLException {
        return new Job(rs.getString("id"), rs.getLong("project_id"), rs.getLong("parent_id"),
                rs.getString("version_name"), rs.getLong("storage_config_id"), rs.getLong("binding_version"),
                rs.getLong("config_version"), rs.getLong("owner_id"), rs.getString("target_prefix"),
                rs.getString("source_key"), rs.getLong("archive_size"), rs.getString("archive_sha"), rs.getString("remote_id"),
                rs.getString("source_version"), rs.getString("source_etag"), rs.getString("status"),
                rs.getBoolean("retryable"), rs.getLong("claim_version"), rs.getInt("attempts"), rs.getInt("file_count"),
                rs.getInt("directory_count"), rs.getInt("completed_count"), rs.getString("error_message"),
                rs.getObject("folder_id", Long.class), rs.getObject("manifest_file_id", Long.class));
    }

    static final class LeaseLost extends RuntimeException {}
}
