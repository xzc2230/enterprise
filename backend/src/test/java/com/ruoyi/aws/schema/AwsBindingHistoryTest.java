package com.ruoyi.aws.schema;

import com.ruoyi.aws.domain.StorageProject;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.dao.DataIntegrityViolationException;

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
        assertThat(projects.insert(project)).isOne();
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
        assertThatThrownBy(() -> projects.insert(invalid)).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(configs.selectById(config.getId()).getFirstBoundAt()).isNull();
        assertThat(configs.deleteUnused(config.getId())).isOne();
    }

    @Test
    void emptyRebindPinsBothConfigurationsOnlyOnSuccess() {
        long project = createProject("empty-history");
        long source = projects.selectById(project).getStorageConfigId();
        long target = createConfiguration();
        // Reproduce a source originally inserted by an older writer.
        jdbc.update("UPDATE tb_aws_storage_config SET first_bound_at=NULL WHERE id=?", source);
        assertThat(projects.rebindEmpty(project, source, target, 1, ACTOR)).isZero();
        assertThat(configs.selectById(target).getFirstBoundAt()).isNull();
        assertThat(projects.rebindEmpty(project, source, target, 0, ACTOR)).isOne();
        var firstBinding = configs.selectById(target).getFirstBoundAt();
        assertThat(firstBinding).isNotNull();
        assertThat(projects.rebindEmpty(project, target, source, 1, ACTOR)).isOne();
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
        assertThat(projects.completeMigration(project, source, target, 0, task, 1, ACTOR)).isPositive();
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
}
