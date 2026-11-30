package com.ruoyi.aws.schema;

import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.domain.AwsValues.TaskStatus;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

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
        assertThat(projects.rebindEmpty(project, source, nextSource, 0, ACTOR)).isOne();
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
