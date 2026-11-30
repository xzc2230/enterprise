package com.ruoyi.aws.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.domain.AwsValues.TaskStatus;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional
class AwsMigrationRecoveryTest extends AwsMigrationFixture {
    private static final String CLEANER = "service:migration-cleaner";
    @Autowired AwsStorageConfigMapper configs;
    @Autowired SqlSessionFactory sessions;

    @Test
    void pendingMigrationPinsTheUnboundDestinationAndBlocksRoutingEdits() {
        long project = createProject("pending-pin");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        long id = migration(project, source, target, 0).getId();
        var destination = configs.selectById(target);
        assertThat(destination.getFirstBoundAt()).isNull();
        destination.setBucket("other-bucket");
        assertThat(configs.update(destination)).isZero();
        destination = configs.selectById(target);
        destination.setStatus(EnabledStatus.DISABLED);
        assertThat(configs.update(destination)).isZero();
        destination = configs.selectById(target);
        destination.setSecretKeyCiphertext("new-credential-envelope");
        assertThat(configs.update(destination)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT JSON_EXTRACT(payload,'$.targetConfigVersion') FROM tb_file_operation_task WHERE id=?
                """, Long.class, id)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(payload,'$.targetIdentityHash')) FROM tb_file_operation_task WHERE id=?
                """, String.class, id)).matches("[a-f0-9]{64}");
        jdbc.update("UPDATE tb_aws_storage_config SET config_version=config_version+1 WHERE id=?", target);
        Instant now = Instant.now();
        assertThat(tasks.claim(id, 0, now, now.plusSeconds(60), ACTOR)).isZero();
        assertThat(tasks.selectDueForUpdate(now, 100)).noneMatch(task -> task.getId() == id);
    }

    @Test
    void verifiedWorkerCannotSwitchATamperedDestinationAndCanBeRetiredAfterExpiry() {
        long project = createProject("verified-pin");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        long id = migration(project, source, target, 0).getId();
        claim(id, 0, ACTOR);
        assertThat(tasks.verifyStorageMigration(id, 1, ACTOR)).isOne();
        var destination = configs.selectById(target);
        destination.setEndpoint("https://example.invalid/changed");
        assertThat(configs.update(destination)).isZero();
        destination = configs.selectById(target);
        destination.setStatus(EnabledStatus.DISABLED);
        assertThat(configs.update(destination)).isZero();
        // Simulate out-of-band drift with an unchanged version to exercise the independent identity check.
        jdbc.update("UPDATE tb_aws_storage_config SET bucket='external-change' WHERE id=?", target);
        assertThat(tasks.verifyStorageMigration(id, 1, ACTOR)).isZero();
        assertThat(projects.completeMigration(project, source, target, 0, id, 1, ACTOR)).isZero();
        assertThat(tasks.retireObsoleteMigration(id, 1, ACTOR, CLEANER)).isZero();
        jdbc.update("UPDATE tb_aws_storage_config SET status='DISABLED' WHERE id=?", target);
        expireLease(id);
        assertThat(tasks.retireObsoleteMigration(id, 1, ACTOR, CLEANER)).isOne();
        assertRetired(id);
        assertThat(projects.selectById(project).getStorageConfigId()).isEqualTo(source);
        destination = configs.selectById(target);
        destination.setStatus(EnabledStatus.ENABLED);
        assertThat(configs.update(destination)).isOne();
        assertThat(configs.selectById(target).getConfigVersion()).isOne();
    }

    @Test
    void expiredOwnerCanBeRetiredOnlyAgainstItsRecordedVersionWorkerAndObsoleteBinding() {
        long project = createProject("expired-rebind");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        long id = migration(project, source, target, 0).getId();
        claim(id, 0, ACTOR);
        expireLease(id);
        assertThat(sessions.getConfiguration().hasStatement(
                "com.ruoyi.aws.mapper.FileOperationTaskMapper.retireObsoleteMigration")).isTrue();
        assertThat(tasks.retireObsoleteMigration(id, 1, ACTOR, CLEANER)).isZero();
        long nextSource = createConfiguration();
        assertThat(projects.rebindEmpty(project, source, nextSource, 0, configVersion(nextSource), ACTOR)).isZero();
        // Simulate drift left by a pre-guard writer to exercise recovery of the obsolete task.
        jdbc.update("UPDATE tb_storage_project SET storage_config_id=?, binding_version=binding_version+1 WHERE id=?", nextSource, project);
        assertThat(tasks.retireObsoleteMigration(id, 0, ACTOR, CLEANER)).isZero();
        assertThat(tasks.retireObsoleteMigration(id, 1, "service:wrong-owner", CLEANER)).isZero();
        assertThat(tasks.retireObsoleteMigration(id, 1, ACTOR, CLEANER)).isOne();
        assertRetired(id);
        long next = migration(project, nextSource, target, 1).getId();
        claim(next, 0, ACTOR);
    }

    @Test
    void obsoleteRowsDoNotConsumeTheRunnableBatchAndCleanupIsBounded() {
        long project = createProject("migration-queue");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        long pending = migration(project, source, target, 0).getId();
        long retry = migration(project, source, target, 0).getId();
        long alert = migration(project, source, target, 0).getId();
        claim(retry, 0, ACTOR);
        assertThat(tasks.releaseStorageMigration(retry, 1, ACTOR, TaskStatus.RETRY, null, "retry")).isOne();
        claim(alert, 0, ACTOR);
        assertThat(tasks.releaseStorageMigration(alert, 1, ACTOR, TaskStatus.ALERT, null, "inspect")).isOne();
        long valid = task(project, "COPY", "PENDING").getId();
        jdbc.update("UPDATE tb_aws_storage_config SET config_version=config_version+1 WHERE id=?", target);
        var ready = tasks.selectDueForUpdate(Instant.now(), 1);
        assertThat(ready).extracting(task -> task.getId()).containsExactly(valid);
        claim(valid, 0, ACTOR);
        assertThat(tasks.retireObsoleteMigrationBatch(1, CLEANER)).isOne();
        assertRetired(pending);
        assertThat(tasks.retireObsoleteMigrationBatch(2, CLEANER)).isEqualTo(2);
        assertRetired(retry);
        assertRetired(alert);
        assertThat(tasks.retireObsoleteMigrationBatch(2, CLEANER)).isZero();
    }

    @Test
    void migrationPayloadContainsOnlyTrustedIdentifiersAndThePinnedDestination() throws Exception {
        long project = createProject("payload-keys");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        String supplied = """
                {"projectId":%d,"sourceStorageConfigId":%d,"targetStorageConfigId":%d,"bindingVersion":0,
                 "targetConfigVersion":777,"targetIdentityHash":"untrusted",
                 "secretKey":"fixture-secret","signedUrl":"https://example.invalid/signed?credential=fixture",
                 "nested":{"accessKey":"fixture-access"}}
                """.formatted(project, source, target);
        var row = task(project, "STORAGE_MIGRATE", "PENDING", supplied);
        assertThat(row.getId()).isNotNull();
        var stored = new ObjectMapper().readTree(tasks.selectById(row.getId()).getPayload());
        var keys = new HashSet<String>();
        stored.fieldNames().forEachRemaining(keys::add);
        assertThat(keys).containsExactlyInAnyOrder("projectId", "sourceStorageConfigId", "targetStorageConfigId",
                "bindingVersion", "targetConfigVersion", "targetIdentityHash");
        assertThat(stored.get("projectId").asLong()).isEqualTo(project);
        assertThat(stored.get("sourceStorageConfigId").asLong()).isEqualTo(source);
        assertThat(stored.get("targetStorageConfigId").asLong()).isEqualTo(target);
        assertThat(stored.get("bindingVersion").asLong()).isZero();
        assertThat(stored.get("targetConfigVersion").asLong()).isZero();
        assertThat(stored.get("targetIdentityHash").asText()).matches("[a-f0-9]{64}");
        assertThat(stored.toString()).doesNotContain("fixture-secret", "fixture-access", "example.invalid");
        claim(row.getId(), 0, ACTOR);
    }

    @Test
    void invalidOrIncompleteMigrationRequestsLeaveNoTaskRow() {
        long project = createProject("payload-invalid");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        for (String payload : List.of(
                "{\"targetConfigId\":" + target + "}",
                "{broken", "[]",
                "{\"sourceConfigId\":\"%d\",\"targetConfigId\":%d,\"bindingVersion\":0}".formatted(source, target),
                "{\"sourceConfigId\":%d,\"targetConfigId\":%d,\"bindingVersion\":-1}".formatted(source, target),
                "{\"projectId\":%d,\"sourceStorageConfigId\":%d,\"targetStorageConfigId\":%d}"
                        .formatted(project, source, target),
                "{\"projectId\":%d,\"sourceStorageConfigId\":%d,\"targetStorageConfigId\":%d,\"bindingVersion\":0}"
                        .formatted(project + 1, source, target))) {
            assertThat(task(project, "STORAGE_MIGRATE", "PENDING", payload).getId()).isNull();
        }
        assertThat(tasks.selectList(project)).isEmpty();
    }

    @Test
    void reviewedCredentialAlertCanRetryAndKeepsItsOperatorHistory() throws Exception {
        long project = createProject("reviewed-alert");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        long id = migration(project, source, target, 0).getId();
        claim(id, 0, "service:worker-one");
        assertThat(tasks.releaseStorageMigration(id, 1, "service:worker-one", TaskStatus.ALERT, null,
                "CREDENTIAL_CHECK_FAILED")).isOne();
        assertThat(sessions.getConfiguration().hasStatement(
                "com.ruoyi.aws.mapper.FileOperationTaskMapper.requeueReviewedStorageMigration")).isTrue();
        String operator = "user:27";
        String reason = "Confirmed access after the provider outage";
        assertThat(tasks.requeueReviewedStorageMigration(id, 1, operator, reason)).isZero();
        assertThat(tasks.requeueReviewedStorageMigration(id, 2, " ", reason)).isZero();
        assertThat(tasks.requeueReviewedStorageMigration(id, 2, operator, " ")).isZero();
        assertThat(tasks.requeueReviewedStorageMigration(id, 2, operator, reason)).isOne();
        assertThat(tasks.requeueReviewedStorageMigration(id, 2, operator, reason)).isZero();
        var ready = tasks.selectById(id);
        assertThat(ready.getStatus()).isEqualTo(TaskStatus.RETRY);
        assertThat(ready.getClaimVersion()).isEqualTo(3);
        assertThat(ready.getLeaseUntil()).isNull();
        assertThat(ready.getNextRetryAt()).isNotNull();
        assertThat(ready.getAttempts()).isZero();
        assertThat(ready.getUpdatedBy()).isEqualTo(operator);
        assertThat(ready.getErrorSummary()).isEqualTo("CREDENTIAL_CHECK_FAILED");
        claim(id, 3, "service:worker-two");
        assertThat(tasks.verifyStorageMigration(id, 4, "service:worker-two")).isOne();
        assertThat(tasks.releaseStorageMigration(id, 4, "service:worker-two", TaskStatus.ALERT, null,
                "RECHECK")).isOne();
        assertThat(tasks.requeueReviewedStorageMigration(id, 5, "user:28", "Reviewed the subsequent recheck")).isOne();
        claim(id, 6, "service:worker-three");
        assertThat(tasks.verifyStorageMigration(id, 7, "service:worker-three")).isOne();
        assertThat(projects.completeMigration(project, source, target, 0, id, 7, "service:worker-three")).isPositive();
        assertThat(tasks.finishStorageMigration(id, 7, "service:worker-three")).isOne();
        var reviews = new ObjectMapper().readTree(tasks.selectById(id).getResult()).get("operatorReviews");
        assertThat(reviews.size()).isEqualTo(2);
        assertThat(reviews.get(0).get("operator").asText()).isEqualTo(operator);
        assertThat(reviews.get(0).get("reason").asText()).isEqualTo(reason);
        assertThat(reviews.get(0).get("previousWorker").asText()).isEqualTo("service:worker-one");
        assertThat(reviews.get(0).get("error").asText()).isEqualTo("CREDENTIAL_CHECK_FAILED");
        assertThat(reviews.get(1).get("operator").asText()).isEqualTo("user:28");
    }

    @Test
    void reviewRejectsDriftTerminalOutcomesAndSwitchReceipts() {
        long project = createProject("nonrecoverable-review");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        long id = migration(project, source, target, 0).getId();
        claim(id, 0, ACTOR);
        assertThat(tasks.releaseStorageMigration(id, 1, ACTOR, TaskStatus.ALERT, null, "review")).isOne();
        assertThat(sessions.getConfiguration().hasStatement(
                "com.ruoyi.aws.mapper.FileOperationTaskMapper.requeueReviewedStorageMigration")).isTrue();
        for (String result : List.of("{\"switched\":true}", "{\"retired\":true}", "{\"outcome\":\"CANCELLED\"}",
                "{\"outcome\":\"RETIRED\"}")) {
            jdbc.update("UPDATE tb_file_operation_task SET result=? WHERE id=?", result, id);
            assertThat(tasks.requeueReviewedStorageMigration(id, 2, "user:27", "reviewed")).isZero();
        }
        jdbc.update("UPDATE tb_file_operation_task SET result=NULL WHERE id=?", id);
        jdbc.update("UPDATE tb_aws_storage_config SET config_version=config_version+1 WHERE id=?", target);
        assertThat(tasks.requeueReviewedStorageMigration(id, 2, "user:27", "reviewed")).isZero();
        assertThat(tasks.retireObsoleteMigration(id, 2, ACTOR, CLEANER)).isOne();
        assertThat(tasks.requeueReviewedStorageMigration(id, 3, "user:27", "reviewed")).isZero();
    }

    @Test
    void oldMigrationRowsKeepTheOriginalMeaningOfTheirPersistedConfigIds() {
        long project = createProject("old-migration");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        String legacyInput = "{\"sourceConfigId\":%d,\"targetConfigId\":%d,\"bindingVersion\":0,"
                .formatted(source, target) + "\"secretKey\":\"fixture-secret\",\"nested\":{\"signedUrl\":\"fixture-url\"}}";
        var row = task(project, "STORAGE_MIGRATE", "PENDING", legacyInput);
        assertThat(tasks.selectById(row.getId()).getPayload()).doesNotContain("secretKey", "signedUrl", "nested");
        // Old writers allowed extra properties. Only the old binding keys identified their original target.
        jdbc.update("""
                UPDATE tb_file_operation_task SET payload=JSON_SET(payload,
                    '$.sourceConfigId',?,'$.targetConfigId',?,'$.sourceStorageConfigId',?,'$.targetStorageConfigId',?)
                WHERE id=?
                """, source, target, target, source, row.getId());
        claim(row.getId(), 0, ACTOR);
        assertThat(tasks.verifyStorageMigration(row.getId(), 1, ACTOR)).isOne();
        assertThat(projects.completeMigration(project, source, target, 0, row.getId(), 1, ACTOR)).isPositive();
    }

    private void assertRetired(long id) {
        var row = tasks.selectById(id);
        assertThat(row.getStatus()).isEqualTo(TaskStatus.ALERT);
        assertThat(row.getUpdatedBy()).isEqualTo(CLEANER);
        assertThat(jdbc.queryForObject("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(result,'$.outcome')) FROM tb_file_operation_task WHERE id=?
                """, String.class, id)).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(result,'$.retired')) FROM tb_file_operation_task WHERE id=?
                """, String.class, id)).isEqualTo("true");
        assertThat(row.getErrorSummary()).isNotBlank();
        assertThat(row.getLeaseUntil()).isNull();
        Instant now = Instant.now();
        assertThat(tasks.claim(id, row.getClaimVersion(), now, now.plusSeconds(60), ACTOR)).isZero();
    }
}
