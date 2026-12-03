package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.domain.FileOperationTask;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import com.ruoyi.aws.dto.UploadProgress;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** Reads only the authorized page's file IDs, in a single project-scoped query. */
@Service
public class UploadProgressReader {
    private static final Set<String> METHODS = Set.of("S3_NATIVE", "STREAM_SHA256", "S3_BATCH");
    private static final Set<String> ERRORS = Set.of("ORIGINAL_VERSION_UNPROVEN", "UPLOAD_DEPENDENCY_REJECTED",
            "UPLOAD_DEPENDENCY_RETRY", "UPLOAD_RETRY_EXHAUSTED");
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    @Autowired
    public UploadProgressReader(JdbcTemplate jdbc, ObjectMapper json) {
        this(new NamedParameterJdbcTemplate(jdbc), json, Clock.systemUTC());
    }

    UploadProgressReader(NamedParameterJdbcTemplate jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc; this.json = json; this.clock = clock;
    }

    public Map<Long, UploadProgress> read(long project, List<FileObject> authorizedFiles) {
        var files = new LinkedHashMap<Long, FileObject>();
        for (var file : authorizedFiles) {
            if (Objects.equals(file.getProjectId(), project)) files.put(file.getId(), file);
        }
        if (files.isEmpty()) return Map.of();
        var tasks = jdbc.query("""
                SELECT t.id,t.project_id,t.business_id,t.result,t.created_at,t.updated_at,t.error_summary
                FROM tb_file_operation_task t
                WHERE t.project_id=:project AND t.business_id IN (:files) AND t.task_type='UPLOAD_INIT'
                ORDER BY t.id DESC
                """, new MapSqlParameterSource("project", project).addValue("files", List.copyOf(files.keySet())),
                (row, n) -> {
                    var task = new FileOperationTask();
                    task.setId(row.getLong("id")); task.setProjectId(row.getLong("project_id"));
                    task.setBusinessId(row.getLong("business_id")); task.setResult(row.getString("result"));
                    var created = row.getTimestamp("created_at"); var updated = row.getTimestamp("updated_at");
                    task.setCreatedAt(created == null ? null : created.toInstant());
                    task.setUpdatedAt(updated == null ? null : updated.toInstant());
                    task.setErrorSummary(row.getString("error_summary"));
                    return task;
                });
        var result = new HashMap<Long, UploadProgress>();
        var seen = new HashSet<Long>();
        for (var task : tasks) {
            var file = files.get(task.getBusinessId());
            if (file == null || !Objects.equals(task.getProjectId(), project) || !seen.add(task.getBusinessId())) continue;
            var progress = progress(task, file.getStatus(), file.getSizeBytes());
            if (progress != null) result.put(file.getId(), progress);
        }
        return result;
    }

    UploadProgress progress(FileOperationTask task, FileStatus status) {
        return progress(task, status, null);
    }

    private UploadProgress progress(FileOperationTask task, FileStatus status, Long trustedSize) {
        JsonNode result;
        try {
            result = json.readTree(task.getResult());
            if (result == null || !result.isObject()) return null;
        } catch (Exception ignored) { return null; }
        String phase = switch (result.path("stage").asText()) {
            case "CREATING", "OPEN" -> "UPLOADING";
            case "CONFIRMING" -> "CONFIRMING";
            case "VERIFYING" -> "VERIFYING";
            case "AVAILABLE" -> "AVAILABLE";
            case "ABORTING" -> "ABORTING";
            case "FAILED", "CLEANUP", "ABORTED", "MANUAL_REVIEW" -> "FAILED";
            default -> null;
        };
        if (phase == null) return null;
        if (status == FileStatus.FAILED) phase = "FAILED";
        Instant started = task.getCreatedAt();
        Instant updated = timestamp(result, "phaseUpdatedAt");
        if (updated == null) updated = task.getUpdatedAt();
        Instant verification = timestamp(result, "verificationStartedAt");
        if ("CONFIRMING".equals(phase) && verification != null) phase = "VERIFYING";
        // Legacy Batch polls update updated_at repeatedly; it cannot establish verification start.
        // Leave that timestamp unknown and report total upload age until a durable start is stored.
        String job = result.path("jobId").asText(null);
        // Batch job IDs are opaque AWS identifiers, never URLs or provider messages.
        if (job != null && !job.matches("[A-Za-z0-9_-]{1,128}")) job = null;
        String method = result.path("verificationMethod").asText(null);
        if (!METHODS.contains(method == null ? "" : method)) method = job == null ? null : "S3_BATCH";
        String error = task.getErrorSummary();
        if (!ERRORS.contains(error == null ? "" : error)) error = null;
        if ("AVAILABLE".equals(phase) || status == FileStatus.AVAILABLE || status == FileStatus.RECYCLED
                || status == FileStatus.DELETING || status == FileStatus.DELETED) error = null;
        boolean active = "CONFIRMING".equals(phase) || "VERIFYING".equals(phase);
        Instant ageFrom = verification == null ? started : verification;
        Instant ageTo = active || "UPLOADING".equals(phase) || "ABORTING".equals(phase) ? clock.instant() : updated;
        long elapsed = ageFrom == null || ageTo == null ? 0 : Math.max(0, Duration.between(ageFrom, ageTo).getSeconds());
        Long verifiedBytes = nonnegativeLong(result.get("verifiedBytes"));
        Long totalBytes = nonnegativeLong(result.get("verificationTotalBytes"));
        // Receipt data is optional and untrusted: only expose a pair bound to this authorized file's size.
        if (!"STREAM_SHA256".equals(method) || trustedSize == null || trustedSize < 0
                || !trustedSize.equals(totalBytes) || verifiedBytes == null || verifiedBytes > trustedSize) {
            verifiedBytes = null;
            totalBytes = null;
        }
        return new UploadProgress(phase, method, started, verification, updated, elapsed, error, job,
                active && elapsed >= 60, verifiedBytes, totalBytes);
    }

    private Long nonnegativeLong(JsonNode value) {
        return value != null && value.isIntegralNumber() && value.canConvertToLong() && value.longValue() >= 0
                ? value.longValue() : null;
    }

    private Instant timestamp(JsonNode result, String name) {
        try { return Instant.parse(result.path(name).asText()); }
        catch (RuntimeException ignored) { return null; }
    }
}
