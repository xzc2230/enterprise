package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.domain.FileOperationTask;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UploadProgressReaderTest {
    private final Instant now = Instant.parse("2026-12-03T08:00:00Z");
    private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    private final UploadProgressReader reader = new UploadProgressReader(jdbc, new ObjectMapper(), Clock.fixed(now, ZoneOffset.UTC));

    @Test void legacyJobsUseUploadAgeBecausePollingTouchesUpdatedTime() {
        var task = task(1, "{\"stage\":\"VERIFYING\",\"jobId\":\"batch-job-1\"}");
        task.setUpdatedAt(now.minusSeconds(90));
        var result = reader.progress(task, FileStatus.UPLOADING);
        assertThat(result.phase()).isEqualTo("VERIFYING");
        assertThat(result.method()).isEqualTo("S3_BATCH");
        assertThat(result.verificationStartedAt()).isNull();
        assertThat(result.elapsedSeconds()).isEqualTo(3600);
        assertThat(result.slow()).isTrue();
    }

    @Test void honorsPersistedTimesAndMethodWithoutLeakingProviderErrors() {
        var task = task(1, "{\"stage\":\"VERIFYING\",\"verificationMethod\":\"STREAM_SHA256\","
                + "\"verificationStartedAt\":\"2026-12-03T07:59:40Z\",\"phaseUpdatedAt\":\"2026-12-03T07:59:50Z\","
                + "\"payload\":\"https://secret/signature\",\"errorCode\":\"SECRET\"}");
        task.setErrorSummary("S3 denied: credential-secret https://secret/signature");
        var result = reader.progress(task, FileStatus.UPLOADING);
        assertThat(result.method()).isEqualTo("STREAM_SHA256");
        assertThat(result.elapsedSeconds()).isEqualTo(20);
        assertThat(result.updatedAt()).isEqualTo(now.minusSeconds(10));
        assertThat(result.errorCode()).isNull();
        assertThat(result.slow()).isFalse();
        assertThat(result.toString()).doesNotContain("secret", "signature", "SECRET");
    }

    @Test void failedCleanupIsTerminalEvenWithAnOldVerificationTime() {
        var task = task(1, "{\"stage\":\"CLEANUP\",\"verificationStartedAt\":\"2026-12-03T07:00:00Z\"}");
        task.setErrorSummary("UPLOAD_RETRY_EXHAUSTED");
        var result = reader.progress(task, FileStatus.FAILED);
        assertThat(result.phase()).isEqualTo("FAILED");
        assertThat(result.errorCode()).isEqualTo("UPLOAD_RETRY_EXHAUSTED");
        assertThat(result.slow()).isFalse();
    }

    @Test void successfulAndRecycledFilesDoNotExposeOldRetryErrors() {
        var task = task(1, "{\"stage\":\"AVAILABLE\"}");
        task.setErrorSummary("UPLOAD_DEPENDENCY_RETRY");
        assertThat(reader.progress(task, FileStatus.AVAILABLE).errorCode()).isNull();
        task.setResult("{\"stage\":\"FAILED\"}");
        for (var status : List.of(FileStatus.RECYCLED, FileStatus.DELETING, FileStatus.DELETED)) {
            assertThat(reader.progress(task, status).errorCode()).isNull();
        }
    }

    @Test void mapsTransferStagesAndIgnoresUnknownMethodsAndBrokenTimestamps() {
        for (String stage : List.of("OPEN", "CREATING")) {
            var task = task(1, "{\"stage\":\"" + stage + "\",\"verificationMethod\":\"https://secret\","
                    + "\"verificationStartedAt\":\"not-a-time\",\"phaseUpdatedAt\":\"bad\"}");
            var result = reader.progress(task, FileStatus.UPLOADING);
            assertThat(result.phase()).isEqualTo("UPLOADING");
            assertThat(result.method()).isNull();
            assertThat(result.verificationStartedAt()).isNull();
            assertThat(result.updatedAt()).isEqualTo(task.getUpdatedAt());
            assertThat(result.elapsedSeconds()).isEqualTo(3600);
            assertThat(result.slow()).isFalse();
        }
    }

    @Test void confirmingBecomesSlowAtSixtySecondsButAvailableNeverDoes() {
        var task = task(1, "{\"stage\":\"CONFIRMING\"}");
        task.setCreatedAt(now.minusSeconds(60));
        assertThat(reader.progress(task, FileStatus.UPLOADING).slow()).isTrue();
        task.setResult("{\"stage\":\"AVAILABLE\"}");
        assertThat(reader.progress(task, FileStatus.AVAILABLE).slow()).isFalse();
    }

    @Test void synchronousStreamDuringConfirmationIsReportedAsVerification() {
        var task = task(1, "{\"stage\":\"CONFIRMING\",\"verificationMethod\":\"STREAM_SHA256\","
                + "\"verificationStartedAt\":\"2026-12-03T07:59:00Z\"}");
        var result = reader.progress(task, FileStatus.UPLOADING);
        assertThat(result.phase()).isEqualTo("VERIFYING");
        assertThat(result.method()).isEqualTo("STREAM_SHA256");
        assertThat(result.elapsedSeconds()).isEqualTo(60);
        assertThat(result.slow()).isTrue();
    }

    @Test void clampsFutureTimesAndKeepsAbortProgressSeparateFromVerification() {
        var task = task(1, "{\"stage\":\"ABORTING\",\"verificationStartedAt\":\"2026-12-03T08:01:00Z\","
                + "\"jobId\":\"https://private?signature=secret\"}");
        var result = reader.progress(task, FileStatus.UPLOADING);
        assertThat(result.phase()).isEqualTo("ABORTING");
        assertThat(result.elapsedSeconds()).isZero();
        assertThat(result.slow()).isFalse();
        assertThat(result.jobId()).isNull();
    }

    @Test void queriesOnlyAuthorizedProjectAndFileIdsOnceAndSelectsLatestTask() {
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(task(2, "{\"stage\":\"VERIFYING\"}"), task(1, "{\"stage\":\"OPEN\"}")));
        var file = file(41, 7);
        var result = reader.read(7, List.of(file, file, file(99, 8)));
        assertThat(result).containsOnlyKeys(41L);
        assertThat(result.get(41L).phase()).isEqualTo("VERIFYING");
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        var params = org.mockito.ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).query(sql.capture(), params.capture(), any(RowMapper.class));
        assertThat(sql.getValue()).contains("t.project_id=:project", "t.business_id IN (:files)", "t.task_type='UPLOAD_INIT'", "ORDER BY t.id DESC");
        assertThat(params.getValue().getValue("project")).isEqualTo(7L);
        assertThat(params.getValue().getValue("files")).isEqualTo(List.of(41L));
    }

    @Test void noQueryForEmptyOrOtherProjectFilesAndMalformedReceiptIsOptional() {
        assertThat(reader.read(7, List.of())).isEmpty();
        assertThat(reader.read(7, List.of(file(1, 8)))).isEmpty();
        verifyNoInteractions(jdbc);
        assertThat(reader.progress(task(1, "not json"), FileStatus.UPLOADING)).isNull();
    }

    @Test void exposesByteProgressOnlyForTrustedFileSizeAndValidIntegralCounts() {
        var file = file(41, 7); file.setSizeBytes(20_000_000L);
        for (String count : List.of("0", "10000000", "20000000")) {
            when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
                    .thenReturn(List.of(task(2, "{\"stage\":\"VERIFYING\",\"verificationMethod\":\"STREAM_SHA256\",\"verifiedBytes\":"
                            + count + ",\"verificationTotalBytes\":20000000}")));
            var value = new ObjectMapper().findAndRegisterModules().valueToTree(reader.read(7, List.of(file)).get(41L));
            assertThat(value.path("verifiedBytes").asLong(-1)).isEqualTo(Long.parseLong(count));
            assertThat(value.path("totalBytes").asLong(-1)).isEqualTo(20_000_000L);
        }
    }

    @Test void omitsMalformedOrMismatchedByteCountsAndHistoricalBatchProgress() {
        var file = file(41, 7); file.setSizeBytes(20_000_000L);
        for (String fields : List.of(
                "\"verifiedBytes\":-1,\"verificationTotalBytes\":20000000",
                "\"verifiedBytes\":20000001,\"verificationTotalBytes\":20000000",
                "\"verifiedBytes\":1.5,\"verificationTotalBytes\":20000000",
                "\"verifiedBytes\":\"12\",\"verificationTotalBytes\":20000000",
                "\"verifiedBytes\":9223372036854775808,\"verificationTotalBytes\":20000000",
                "\"verifiedBytes\":12,\"verificationTotalBytes\":19999999",
                "\"verifiedBytes\":12,\"verificationTotalBytes\":\"20000000\"",
                "\"verifiedBytes\":12,\"verificationTotalBytes\":null")) {
            when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
                    .thenReturn(List.of(task(2, "{\"stage\":\"VERIFYING\",\"verificationMethod\":\"STREAM_SHA256\"," + fields + "}")));
            var value = new ObjectMapper().findAndRegisterModules().valueToTree(reader.read(7, List.of(file)).get(41L));
            assertThat(value.has("verifiedBytes")).as(fields).isFalse();
            assertThat(value.has("totalBytes")).as(fields).isFalse();
        }
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(task(2, "{\"stage\":\"AVAILABLE\",\"jobId\":\"old-batch\",\"verifiedBytes\":12,\"verificationTotalBytes\":20000000}")));
        var legacy = new ObjectMapper().findAndRegisterModules().valueToTree(reader.read(7, List.of(file)).get(41L));
        assertThat(legacy.path("method").asText()).isEqualTo("S3_BATCH");
        assertThat(legacy.has("verifiedBytes")).isFalse();
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(task(2, "{\"stage\":\"VERIFYING\",\"verificationMethod\":\"STREAM_SHA256\",\"verifiedBytes\":12,\"verificationTotalBytes\":20000000}")));
        for (Long untrustedSize : java.util.Arrays.asList(null, -1L)) {
            file.setSizeBytes(untrustedSize);
            var value = new ObjectMapper().findAndRegisterModules().valueToTree(reader.read(7, List.of(file)).get(41L));
            assertThat(value.has("totalBytes")).isFalse();
            assertThat(value.has("verifiedBytes")).isFalse();
        }
    }

    private FileOperationTask task(long id, String result) {
        var t = new FileOperationTask();
        t.setId(id); t.setBusinessId(41L); t.setProjectId(7L); t.setTaskType("UPLOAD_INIT");
        t.setResult(result); t.setCreatedAt(now.minusSeconds(3600)); t.setUpdatedAt(now.minusSeconds(5));
        return t;
    }
    private FileObject file(long id, long project) {
        var f = new FileObject(); f.setId(id); f.setProjectId(project); f.setStatus(FileStatus.UPLOADING); return f;
    }
}
