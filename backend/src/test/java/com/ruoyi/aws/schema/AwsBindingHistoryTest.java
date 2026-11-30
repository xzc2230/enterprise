package com.ruoyi.aws.schema;

import com.ruoyi.aws.domain.StorageProject;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.dao.DataIntegrityViolationException;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Transactional
class AwsBindingHistoryTest extends AwsMigrationFixture {
    @Autowired AwsStorageConfigMapper configs;

    @Test
    void projectInsertPermanentlyPinsRoutingAndDeletion() {
        long source = createConfiguration();
        jdbc.update("INSERT INTO tb_version_merchant (merchant_no) VALUES ('insert-history')");
        var project = project("insert-history", source);
        assertThat(projects.insert(project)).isZero();
        assertThat(projects.insertVerified(project, version(source))).isOne();
        assertThat(version(source)).isEqualTo(1);
        assertThat(project.getId()).isPositive();
        jdbc.update("DELETE FROM tb_storage_project WHERE id=?", project.getId());
        assertHistoricallyBound(source);
    }

    @Test
    void unguardedMapperCallCannotInsertANeverBoundConfiguration() {
        long source = createConfiguration();
        jdbc.update("INSERT INTO tb_version_merchant (merchant_no) VALUES ('direct-insert')");
        var project = project("direct-insert", source);
        assertThat(projects.insertProject(project)).isZero();
        assertThat(projects.selectList("direct-insert")).isEmpty();
        assertThat(configs.selectById(source).getFirstBoundAt()).isNull();
    }

    @Test
    void missingConfigurationStillFailsTheNormalInsert() {
        jdbc.update("INSERT INTO tb_version_merchant (merchant_no) VALUES ('missing-config')");
        assertThatThrownBy(() -> projects.insert(project("missing-config", -1L)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(projects.selectList("missing-config")).isEmpty();
    }

    private StorageProject project(String merchant, long configId) {
        var project = new StorageProject();
        project.setMerchantNo(merchant);
        project.setProjectCode("app");
        project.setProjectName("App");
        project.setStorageConfigId(configId);
        project.setRootPrefix("app/");
        project.setCurrency("USD");
        project.setCreatedBy(ACTOR);
        return project;
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void failedProjectInsertRollsBackItsBindingStampWithoutACallerTransaction() {
        var config = new AwsStorageConfig();
        config.setName("rollback");
        config.setRegion("us-west-1");
        config.setBucket("rollback");
        config.setAccessKeyCiphertext("fixture");
        config.setSecretKeyCiphertext("fixture");
        config.setCreatedBy(ACTOR);
        assertThat(configs.insert(config)).isOne();
        var invalid = new StorageProject();
        invalid.setStorageConfigId(config.getId());
        assertThatThrownBy(() -> projects.insertVerified(invalid, version(config.getId())))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(configs.selectById(config.getId()).getFirstBoundAt()).isNull();
        assertThat(version(config.getId())).isZero();
        assertThat(configs.deleteUnused(config.getId())).isOne();
    }

    @Test
    void emptyRebindPinsBothConfigurationsOnlyOnSuccess() {
        long project = createProject("empty-history");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        // Reproduce a source originally inserted by an older writer.
        jdbc.update("UPDATE tb_aws_storage_config SET first_bound_at=NULL WHERE id=?", source);
        assertThat(projects.rebindEmpty(project, source, target, 0, ACTOR)).isZero();
        assertThat(projects.rebindEmpty(project, source, target, 1, version(target), ACTOR)).isZero();
        assertThat(projects.rebindEmpty(project, source, target, 0, version(target) + 1, ACTOR)).isZero();
        assertThat(configs.selectById(target).getFirstBoundAt()).isNull();
        assertThat(projects.rebindEmpty(project, source, target, 0, version(target), ACTOR)).isOne();
        assertThat(version(source)).isEqualTo(1);
        assertThat(version(target)).isEqualTo(1);
        var firstBinding = configs.selectById(target).getFirstBoundAt();
        assertThat(firstBinding).isNotNull();
        assertThat(projects.rebindEmpty(project, target, source, 1, version(source), ACTOR)).isOne();
        assertThat(version(source)).isEqualTo(2);
        assertThat(version(target)).isEqualTo(2);
        assertThat(configs.selectById(target).getFirstBoundAt()).isEqualTo(firstBinding);
        jdbc.update("DELETE FROM tb_storage_project WHERE id=?", project);
        assertHistoricallyBound(source);
        assertHistoricallyBound(target);
    }

    @Test
    void verifiedMigrationAlsoPreservesItsLegacySource() {
        long project = createProject("migration-history");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        jdbc.update("UPDATE tb_aws_storage_config SET first_bound_at=NULL WHERE id=?", source);
        long task = migration(project, source, target, 0).getId();
        claim(task, 0, ACTOR);
        assertThat(projects.completeMigration(project, source, target, 0, task, 1, ACTOR)).isZero();
        assertThat(configs.selectById(target).getFirstBoundAt()).isNull();
        assertThat(tasks.verifyStorageMigration(task, 1, ACTOR)).isOne();
        for (long protectedConfig : new long[] { source, target }) {
            journal(protectedConfig, true);
            assertThat(projects.completeMigration(project, source, target, 0, task, 1, ACTOR)).isZero();
            assertThat(version(source)).isZero();
            assertThat(version(target)).isZero();
            journal(protectedConfig, false);
        }
        assertThat(projects.completeMigration(project, source, target, 0, task, 1, ACTOR)).isPositive();
        assertThat(version(source)).isEqualTo(1);
        assertThat(version(target)).isEqualTo(1);
        assertThat(tasks.finishStorageMigration(task, 1, ACTOR)).isOne();
        jdbc.update("DELETE FROM tb_file_operation_task WHERE id=?", task);
        jdbc.update("DELETE FROM tb_storage_project WHERE id=?", project);
        assertHistoricallyBound(source);
        assertHistoricallyBound(target);
    }

    private void assertHistoricallyBound(long configId) {
        var config = configs.selectById(configId);
        assertThat(config.getFirstBoundAt()).isNotNull();
        config.setBucket("relocated");
        assertThat(configs.update(config)).isZero();
        assertThat(configs.deleteUnused(configId)).isZero();
    }

    private Long version(long id) {
        return configs.selectById(id).getConfigVersion();
    }

    private void journal(long config, boolean present) {
        jdbc.update("UPDATE tb_aws_storage_config SET probe_cleanup = ? WHERE id = ?", present ? "{\"key\":\"pending\"}" : null, config);
    }

    @Test
    void liveOrExpiredJournalBlocksProjectAdmissionAndBothSidesOfRebinding() {
        long project = createProject("journal-guard");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        for (long protectedConfig : new long[] { source, target }) {
            journal(protectedConfig, true);
            var additional = project("journal-guard", protectedConfig);
            additional.setProjectCode("additional");
            assertThat(projects.insertVerified(additional, version(protectedConfig))).isZero();
            assertThat(projects.rebindEmpty(project, source, target, 0, version(target), ACTOR)).isZero();
            assertThat(version(source)).isZero();
            assertThat(version(target)).isZero();
            journal(protectedConfig, false);
        }
        assertThat(projects.selectList("journal-guard")).hasSize(1);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentVerifiedAdmissionsConsumeTheGenerationExactlyOnceBetweenProbePages() throws Exception {
        var config = new AwsStorageConfig();
        config.setName("competing admissions");
        config.setRegion("us-west-1");
        config.setBucket("competing");
        config.setAccessKeyCiphertext("fixture");
        config.setSecretKeyCiphertext("fixture");
        config.setCreatedBy(ACTOR);
        configs.insert(config);
        long id = config.getId();
        long expected = version(id);
        jdbc.update("UPDATE tb_aws_storage_config SET probe_progress=JSON_OBJECT('configVersion',?) WHERE id=?", expected, id);
        jdbc.update("INSERT INTO tb_version_merchant (merchant_no) VALUES ('concurrent-bind')");
        var start = new CountDownLatch(1);
        var ready = new CountDownLatch(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(admission("first", id, expected, ready, start));
            var second = pool.submit(admission("second", id, expected, ready, start));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(first.get(15, TimeUnit.SECONDS) + second.get(15, TimeUnit.SECONDS)).isOne();
        } finally {
            start.countDown();
        }
        assertThat(version(id)).isEqualTo(expected + 1);
        assertThat(jdbc.queryForObject("SELECT probe_progress->>'$.configVersion' FROM tb_aws_storage_config WHERE id=?",
                Long.class, id)).isEqualTo(expected);
        assertThat(projects.selectList("concurrent-bind")).hasSize(1);
        var stale = project("concurrent-bind", id);
        stale.setProjectCode("stale");
        assertThat(projects.insertVerified(stale, expected)).isZero();
        assertThat(projects.insertVerified(stale, expected + 1)).isOne();
        assertThat(version(id)).isEqualTo(expected + 2);
    }

    private Callable<Integer> admission(String code, long id, long expected, CountDownLatch ready, CountDownLatch start) {
        return () -> {
            var row = project("concurrent-bind", id);
            row.setProjectCode(code);
            ready.countDown();
            if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("admission start timed out");
            return projects.insertVerified(row, expected);
        };
    }
}
