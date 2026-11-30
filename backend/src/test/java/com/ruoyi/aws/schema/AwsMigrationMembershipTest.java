package com.ruoyi.aws.schema;

import com.ruoyi.aws.domain.StorageProject;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Transactional
class AwsMigrationMembershipTest extends AwsMigrationFixture {
    @Autowired AwsStorageConfigMapper configs;

    @Test
    void enqueueAfterVerificationPinsBothConfigurationsAgainstOrdinaryMembershipChanges() {
        long first = createProject("ordinary-pin");
        long source = projects.selectById(first).getStorageConfigId();
        long target = createConfiguration();
        long other = createProject("unrelated-project");
        long otherConfig = projects.selectById(other).getStorageConfigId();
        long verified = configVersion(target);
        long task = migration(first, source, target, 0).getId();

        for (long pinned : new long[] { source, target }) {
            var newProject = additional(pinned, "ordinary-pin");
            assertThat(projects.insertVerified(newProject, configVersion(pinned))).isZero();
            assertThat(projects.rebindEmpty(other, otherConfig, pinned, 0, configVersion(pinned), ACTOR)).isZero();
        }
        assertThat(projects.rebindEmpty(first, source, otherConfig, 0, configVersion(otherConfig), ACTOR)).isZero();
        assertThat(projects.selectById(other).getBindingVersion()).isZero();
        assertThat(projects.selectById(first).getBindingVersion()).isZero();
        assertThat(configVersion(target)).isEqualTo(verified);
        assertThat(configVersion(source)).isZero();
        assertThat(configVersion(otherConfig)).isZero();
        switchAndFinish(first, source, target, task);
        assertThat(projects.insertVerified(additional(target, "ordinary-pin"), configVersion(target))).isOne();
    }

    @Test
    void migrationsQueuedForDifferentProjectsCanBothSwitchToTheSameDestination() {
        long first = createProject("shared-route-a");
        long second = createProject("shared-route-b");
        long sourceA = projects.selectById(first).getStorageConfigId();
        long sourceB = projects.selectById(second).getStorageConfigId();
        long target = createConfiguration();
        var destination = configs.selectById(target);
        destination.setSecretKeyCiphertext("rotated-envelope");
        assertThat(configs.update(destination)).isOne();
        long route = configVersion(target);
        long taskA = migration(first, sourceA, target, 0).getId();
        long taskB = migration(second, sourceB, target, 0).getId();
        // This task was queued before the route-version column existed.
        jdbc.update("UPDATE tb_file_operation_task SET target_route_version=NULL WHERE id=?", taskB);
        switchAndFinish(first, sourceA, target, taskA);
        assertThat(configVersion(target)).isEqualTo(route + 1);
        assertThat(tasks.retireObsoleteMigration(taskB, 0, ACTOR, "service:cleaner")).isZero();
        switchAndFinish(second, sourceB, target, taskB);
        assertThat(configVersion(target)).isEqualTo(route + 2);
        assertThat(projects.selectById(first).getStorageConfigId()).isEqualTo(target);
        assertThat(projects.selectById(second).getStorageConfigId()).isEqualTo(target);
        long third = createProject("shared-route-c");
        long sourceC = projects.selectById(third).getStorageConfigId();
        long taskC = migration(third, sourceC, target, 0).getId();
        assertThat(jdbc.queryForObject("SELECT payload->>'$.targetConfigVersion' FROM tb_file_operation_task WHERE id=?",
                Long.class, taskC)).isEqualTo(route + 2);
        switchAndFinish(third, sourceC, target, taskC);
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void transactionWithPreEnqueueSnapshotStillRejectsAdmission(@Autowired PlatformTransactionManager manager) throws Exception {
        var tx = new TransactionTemplate(manager);
        long project = tx.execute(status -> createProject("concurrent-pin"));
        long source = projects.selectById(project).getStorageConfigId();
        long target = tx.execute(status -> createConfiguration());
        var checked = new CountDownLatch(1);
        var enqueued = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var admission = workers.submit(() -> tx.execute(status -> {
                long expected = configVersion(source);
                assertThat(tasks.selectList(project)).isEmpty();
                checked.countDown();
                await(enqueued);
                assertThat(projects.rebindEmpty(project, source, target, 0, configVersion(target), ACTOR)).isZero();
                return projects.insertVerified(additional(source, "concurrent-pin"), expected);
            }));
            try {
                await(checked);
                tx.executeWithoutResult(status -> migration(project, source, target, 0));
            } finally {
                enqueued.countDown();
            }
            assertThat(admission.get(20, TimeUnit.SECONDS)).isZero();
        }
        assertThat(configVersion(source)).isZero();
        tx.executeWithoutResult(status -> switchAndFinish(project, source, target, tasks.selectList(project).getFirst().getId()));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(15, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void enqueuingMustAcquireBothAffectedConfigurationLocks(@Autowired PlatformTransactionManager manager) throws Exception {
        var tx = new TransactionTemplate(manager);
        long project = tx.execute(status -> createProject("enqueue-lock"));
        long source = projects.selectById(project).getStorageConfigId();
        long target = tx.execute(status -> createConfiguration());
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (long held : new long[] { source, target }) {
                tx.executeWithoutResult(locked -> {
                    configs.selectByIdForUpdate(held);
                    var enqueue = workers.submit(() -> tx.execute(worker -> {
                        int previous = jdbc.queryForObject("SELECT @@SESSION.innodb_lock_wait_timeout", Integer.class);
                        jdbc.update("SET SESSION innodb_lock_wait_timeout=1");
                        try {
                            return migration(project, source, target, 0);
                        } finally {
                            jdbc.update("SET SESSION innodb_lock_wait_timeout=?", previous);
                        }
                    }));
                    assertThatThrownBy(() -> enqueue.get(15, TimeUnit.SECONDS))
                            .rootCause().isInstanceOfSatisfying(SQLException.class,
                                    cause -> assertThat(cause.getErrorCode()).isEqualTo(1205));
                });
            }
        }
        assertThat(tasks.selectList(project)).isEmpty();
        tx.executeWithoutResult(status -> switchAndFinish(project, source, target, migration(project, source, target, 0).getId()));
    }

    private void switchAndFinish(long project, long source, long target, long task) {
        claim(task, 0, ACTOR);
        assertThat(tasks.verifyStorageMigration(task, 1, ACTOR)).isOne();
        assertThat(projects.completeMigration(project, source, target, 0, task, 1, ACTOR)).isPositive();
        assertThat(tasks.finishStorageMigration(task, 1, ACTOR)).isOne();
    }

    private static StorageProject additional(long config, String merchant) {
        var row = new StorageProject();
        row.setStorageConfigId(config);
        row.setMerchantNo(merchant);
        row.setProjectCode("extra");
        row.setProjectName("Extra");
        row.setCurrency("USD");
        row.setRootPrefix("extra/");
        row.setCreatedBy(ACTOR);
        return row;
    }
}
