package com.ruoyi.aws.schema;

import com.ruoyi.aws.domain.AwsValues.BillingItem;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.domain.AwsValues.EntryKind;
import com.ruoyi.aws.domain.AwsValues.FailureKind;
import com.ruoyi.aws.domain.AwsValues.FileOrigin;
import com.ruoyi.aws.domain.AwsValues.FileStatus;
import com.ruoyi.aws.domain.AwsValues.TaskStatus;
import com.ruoyi.aws.domain.FileObject;
import com.ruoyi.aws.domain.FileOperationTask;
import com.ruoyi.aws.domain.ProjectBillDetail;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.mapper.FileObjectMapper;
import com.ruoyi.aws.mapper.FileOperationTaskMapper;
import com.ruoyi.aws.mapper.ProjectBillDetailMapper;
import com.ruoyi.aws.mapper.StorageProjectMapper;

import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AwsSchemaMigrationTest extends AwsDatabaseFixture {
    @Autowired SqlSessionFactory sessions;

    @Test
    void flywayCreatesAllBusinessTablesWithAuditedRows() {
        var tables = jdbc.queryForList("""
                SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()
                """, String.class);
        for (String name : List.of("aws_storage_config", "storage_project", "file_folder", "file_object",
                "file_operation_task", "version_release", "version_release_file", "download_record",
                "usage_daily", "billing_price_rule", "project_bill", "project_bill_detail")) {
            String table = "tb_" + name;
            assertThat(tables).contains(table);
            assertThat(jdbc.queryForList("""
                    SELECT column_name FROM information_schema.columns
                    WHERE table_schema = DATABASE() AND table_name = ?
                    """, String.class, table)).as(table).contains("created_at", "updated_at", "created_by", "updated_by");
        }
        assertThat(jdbc.queryForObject(
                "SELECT success FROM flyway_schema_history WHERE version = '1.2.0'", Boolean.class)).isTrue();
    }

    @Test
    void enforcesProjectBoundariesAndIndexedBusinessKeys() {
        var indexes = jdbc.queryForList("""
                SELECT CONCAT(table_name, ':', non_unique, ':', GROUP_CONCAT(column_name ORDER BY seq_in_index))
                FROM information_schema.statistics WHERE table_schema = DATABASE()
                GROUP BY table_name, index_name, non_unique
                """, String.class);
        assertThat(indexes).contains("tb_storage_project:0:merchant_no,project_code",
                "tb_file_folder:0:project_id,active_parent,active_name", "tb_file_folder:1:project_id,parent_id,status",
                "tb_file_object:0:storage_config_id,object_key,storage_key_slot", "tb_file_object:0:project_id,folder_id,active_name",
                "tb_file_object:1:status,purge_after,id", "tb_file_object:1:project_id,folder_id,status",
                "tb_file_folder:1:project_id,recycle_batch_id,status", "tb_file_object:1:project_id,recycle_batch_id,status",
                "tb_storage_project:0:legacy_merchant", "tb_file_folder:0:root_project",
                "tb_file_operation_task:0:project_id,effective_month",
                "tb_file_operation_task:0:project_id,upload_session_hash,part_number,attempt_id",
                "tb_file_operation_task:0:subject_id,project_id,operation,key_hash",
                "tb_file_operation_task:1:status,next_retry_at,id", "tb_version_release:0:release_no",
                "tb_version_release:0:project_id,platform,channel,release_type,published_slot",
                "tb_version_release:1:project_id,platform,channel,release_type,status",
                "tb_version_release_file:0:release_id,file_id,file_role", "tb_version_release_file:1:file_id,release_id",
                "tb_download_record:0:request_id", "tb_download_record:1:project_id,request_date,status",
                "tb_usage_daily:0:project_id,usage_date,usage_type", "tb_usage_daily:1:usage_date,project_id",
                "tb_billing_price_rule:0:region,item,currency,effective_from",
                "tb_project_bill:0:project_id,period_type,period_start,period_end", "tb_project_bill:1:period_start,period_end,status",
                "tb_project_bill_detail:0:bill_id,item,price_rule_id,base_slot", "tb_project_bill_detail:0:adjustment_key,line_no");
        var references = jdbc.queryForList("""
                SELECT CONCAT(table_name, '.', column_name, '->', referenced_table_name, '.', referenced_column_name)
                FROM information_schema.key_column_usage
                WHERE table_schema = DATABASE() AND referenced_table_name IS NOT NULL
                """, String.class);
        assertThat(references).contains(
                "tb_storage_project.storage_config_id->tb_aws_storage_config.id",
                "tb_file_folder.parent_id->tb_file_folder.id", "tb_file_object.folder_id->tb_file_folder.id",
                "tb_file_folder.recycle_batch_id->tb_file_operation_task.id", "tb_file_object.recycle_batch_id->tb_file_operation_task.id",
                "tb_version_release_file.release_id->tb_version_release.id", "tb_version_release_file.file_id->tb_file_object.id",
                "tb_project_bill_detail.bill_id->tb_project_bill.id", "tb_project_bill_detail.source_detail_id->tb_project_bill_detail.id",
                "tb_usage_daily.price_rule_id->tb_billing_price_rule.id");
    }

    @Test
    void preservesSnapshotAndObjectPrecision() {
        var columns = jdbc.queryForList("""
                SELECT CONCAT(table_name, '.', column_name, ':', column_type) FROM information_schema.columns
                WHERE table_schema = DATABASE()
                """, String.class);
        assertThat(columns).contains("tb_file_object.size_bytes:bigint", "tb_file_object.sha256:char(64)",
                "tb_file_operation_task.payload:json", "tb_file_operation_task.result:json",
                "tb_file_operation_task.business_id:bigint",
                "tb_usage_daily.currency:char(3)", "tb_usage_daily.unit_size_snapshot:decimal(20,8)",
                "tb_usage_daily.unit_price_snapshot:decimal(20,8)", "tb_usage_daily.raw_quantity:bigint",
                "tb_project_bill.total_amount:decimal(20,8)", "tb_project_bill_detail.unit_price:decimal(20,8)",
                "tb_project_bill_detail.amount:decimal(20,8)", "tb_billing_price_rule.unit_price:decimal(20,8)");
    }

    @Test
    @Transactional
    void recycleMembershipRequiresARecycleTaskOwnedByTheProject() {
        long project = createProject("batch-test");
        jdbc.update("""
                INSERT INTO tb_file_operation_task (project_id, merchant_no, task_type, operation, subject_id, key_hash,
                    payload_hash, payload, status, created_by, updated_by)
                VALUES (?, 'batch-test', 'COPY', 'copy', 'user:1', REPEAT('a',64), REPEAT('b',64), '{}',
                    'PENDING', 'user:1','user:1')
                """, project);
        long copyTask = lastId();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO tb_file_folder (project_id, folder_name, path_cache, depth, status, recycle_batch_id,
                    recycled_at, purge_after, created_by, updated_by)
                VALUES (?, 'folder', '/folder', 1, 'RECYCLED', ?, NOW(), NOW(), 'user:1','user:1')
                """, project, copyTask)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void taskMapperScopesReplayAndClaimsReadyRows(@Autowired FileOperationTaskMapper tasks) {
        long project = createProject("tasks");
        FileOperationTask first = new FileOperationTask();
        first.setProjectId(project);
        first.setMerchantNo("tasks");
        first.setTaskType("COPY");
        first.setOperation("file.copy");
        first.setSubjectId("user:1");
        first.setKeyHash("a".repeat(64));
        first.setPayloadHash("b".repeat(64));
        first.setPayload("{\"targetConfig\": 10}");
        first.setStatus(TaskStatus.PENDING);
        first.setCreatedBy("user:1");
        assertThat(tasks.insert(first)).isOne();
        long firstId = first.getId();
        assertThatThrownBy(() -> tasks.insert(first)).isInstanceOf(DuplicateKeyException.class);
        first.setSubjectId("user:2");
        assertThat(tasks.insert(first)).isOne();
        var loaded = tasks.selectByIdentity("user:1", project, first.getOperation(), first.getKeyHash());
        assertThat(loaded.getId()).isEqualTo(firstId);
        assertThat(loaded.getUpdatedBy()).isEqualTo("user:1");
        assertThat(loaded.getStatus()).isEqualTo(TaskStatus.PENDING);
        assertThat(tasks.selectDueForUpdate(Instant.now(), 10)).extracting(FileOperationTask::getId)
                .contains(firstId, first.getId());
        Instant now = Instant.now();
        assertThat(tasks.claim(firstId, loaded.getClaimVersion(), now, now.plusSeconds(60), "user:1")).isOne();
        assertThat(tasks.claim(firstId, loaded.getClaimVersion(), now, now.plusSeconds(60), "user:1")).isZero();
    }

    @Test
    @Transactional
    void currencyMonthHasAnIndependentBusinessKey(@Autowired FileOperationTaskMapper tasks) {
        long project = createProject("currency");
        FileOperationTask change = new FileOperationTask();
        change.setProjectId(project);
        change.setMerchantNo("currency");
        change.setTaskType("CURRENCY_CHANGE");
        change.setOperation("project.currency");
        change.setSubjectId("user:1");
        change.setKeyHash("a".repeat(64));
        change.setPayloadHash("b".repeat(64));
        change.setPayload("{}");
        change.setCurrency("USD");
        change.setEffectiveMonth(LocalDate.of(2027, 1, 1));
        change.setStatus(TaskStatus.SUCCEEDED);
        change.setCreatedBy("user:1");
        assertThat(tasks.insert(change)).isOne();
        change.setKeyHash("c".repeat(64));
        change.setSubjectId("user:2");
        assertThatThrownBy(() -> tasks.insert(change)).isInstanceOf(DuplicateKeyException.class);
        change.setEffectiveMonth(LocalDate.of(2027, 2, 1));
        assertThat(tasks.insert(change)).isOne();
        assertThat(tasks.selectById(change.getId()).getEffectiveMonth()).isEqualTo(change.getEffectiveMonth());
    }

    @Test
    @Transactional
    void frozenDetailsKeepTheirOriginalPriceAndAmount(@Autowired ProjectBillDetailMapper details) {
        long project = createProject("bills");
        jdbc.update("""
                INSERT INTO tb_billing_price_rule (region, item, currency, effective_from,
                    unit_size, unit_price, created_by, updated_by)
                VALUES ('us-east-1','DOWNLOAD_REQUEST','USD','2026-01-01',1000,0.00000015,'user:1','user:1')
                """);
        long price = lastId();
        long frozen = createBill(project, 1, "CALCULATED");
        long open = createBill(project, 2, "OPEN");
        ProjectBillDetail line = new ProjectBillDetail();
        line.setBillId(frozen);
        line.setCurrency("USD");
        line.setItem(BillingItem.DOWNLOAD_REQUEST);
        line.setRawQuantity(1000L);
        line.setUnit("request");
        line.setUnitSize(new BigDecimal("1000"));
        line.setUnitPrice(new BigDecimal("0.00000015"));
        line.setAmount(new BigDecimal("0.01"));
        line.setPriceRuleId(price);
        line.setEntryKind(EntryKind.BASE);
        line.setCreatedBy("user:1");
        assertThat(details.insert(line)).isOne();
        var original = details.selectById(line.getId());
        assertThat(original.getUnitPrice()).isEqualByComparingTo("0.00000015");
        jdbc.update("UPDATE tb_project_bill SET status='FROZEN', frozen_at=NOW() WHERE id=?", frozen);
        original.setAmount(BigDecimal.ONE);
        assertThat(details.update(original)).isZero();
        original.setBillId(open);
        assertThat(details.update(original)).isZero();
        line.setEntryKind(EntryKind.ADJUSTMENT);
        line.setSourceDetailId(original.getId());
        line.setAdjustmentKey("invoice-adjustment");
        line.setLineNo(1);
        line.setAdjustmentReason("approved correction");
        assertThat(details.insert(line)).isOne();
        assertThatThrownBy(() -> details.insert(line)).isInstanceOf(DuplicateKeyException.class);
        assertThat(details.selectById(original.getId()).getAmount()).isEqualByComparingTo("0.01");
    }

    @Test
    @Transactional
    void onlyDeletedFilesReleaseTheirStorageKey() {
        long project = createProject("reuse-key");
        long config = jdbc.queryForObject("SELECT storage_config_id FROM tb_storage_project WHERE id=?", Long.class, project);
        jdbc.update("""
                INSERT INTO tb_file_folder (project_id, folder_name, path_cache, depth, status, created_by, updated_by)
                VALUES (?, '/', '/', 0, 'ACTIVE', 'user:1', 'user:1')
                """, project);
        long folder = lastId();
        String insert = """
                INSERT INTO tb_file_object (project_id,folder_id,storage_config_id,display_name,object_key,origin,
                    size_bytes,sha256,status,created_by,updated_by)
                VALUES (?,?,?,?,'path/original.txt','S3',1,REPEAT('a',64),?,'user:1','user:1')
                """;
        jdbc.update(insert, project, folder, config, "original.txt", "DELETING");
        long oldId = lastId();
        assertThatThrownBy(() -> jdbc.update(insert, project, folder, config, "attempt.txt", "UPLOADING"))
                .isInstanceOf(DuplicateKeyException.class);

        jdbc.update("UPDATE tb_file_object SET status='DELETED' WHERE id=?", oldId);
        assertThat(jdbc.update(insert, project, folder, config, "original.txt", "UPLOADING")).isOne();
        assertThat(jdbc.update(insert, project, folder, config, "older.txt", "DELETED")).isOne();
        assertThat(jdbc.queryForObject("SELECT object_key FROM tb_file_object WHERE id=?", String.class, oldId))
                .isEqualTo("path/original.txt");
        assertThatThrownBy(() -> jdbc.update(insert, project, folder, config, "attempt.txt", "UPLOADING"))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    @Transactional
    void fileNamesDistinguishFailedUploadsFromMissingObjects(@Autowired FileObjectMapper files) {
        long project = createProject("names");
        long config = jdbc.queryForObject("SELECT storage_config_id FROM tb_storage_project WHERE id=?",
                Long.class, project);
        jdbc.update("""
                INSERT INTO tb_file_folder (project_id, folder_name, path_cache, depth, status, created_by, updated_by)
                VALUES (?, '/', '/', 0, 'ACTIVE', 'user:1', 'user:1')
                """, project);
        FileObject object = new FileObject();
        object.setProjectId(project);
        object.setFolderId(lastId());
        object.setStorageConfigId(config);
        object.setOrigin(FileOrigin.S3);
        object.setObjectKey("upload/one");
        object.setDisplayName("manual.pdf");
        object.setSha256("a".repeat(64));
        object.setSizeBytes(4294967296L);
        object.setStatus(FileStatus.UPLOADING);
        object.setCreatedBy("user:1");
        assertThat(files.insert(object)).isOne();
        var uploading = files.selectByIdForUpdate(object.getId());
        assertThat(uploading.getSizeBytes()).isEqualTo(4294967296L);
        object.setObjectKey("upload/two");
        assertThatThrownBy(() -> files.insert(object)).isInstanceOf(DuplicateKeyException.class);
        assertThat(files.markFailed(project, uploading.getId(), FailureKind.RECONCILIATION, "user:1")).isZero();
        assertThat(files.markFailed(project, uploading.getId(), FailureKind.UPLOAD, "user:1")).isOne();
        assertThat(files.insert(object)).isOne();
        var available = files.selectById(object.getId());
        assertThat(files.confirmUpload(project, available.getId(), "etag", "user:1")).isOne();
        assertThat(files.confirmUpload(project, available.getId(), "etag", "user:1")).isZero();
        assertThat(files.markFailed(project, available.getId(), FailureKind.UPLOAD, "user:1")).isZero();
        assertThat(files.markFailed(project, available.getId(), FailureKind.RECONCILIATION, "user:1")).isOne();
        object.setObjectKey("upload/three");
        assertThatThrownBy(() -> files.insert(object)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    @Transactional
    void boundConfigKeepsItsDestinationAndCountsDisabledProjects(@Autowired AwsStorageConfigMapper configs,
                                                                 @Autowired StorageProjectMapper projects) {
        long projectId = createProject("binding");
        var project = projects.selectByIdForUpdate(projectId);
        var storage = configs.selectByIdForUpdate(project.getStorageConfigId());
        storage.setFirstBoundAt(Instant.now());
        assertThat(configs.update(storage)).isOne();
        assertThat(configs.update(storage)).isZero();

        project.setStatus(EnabledStatus.DISABLED);
        assertThat(projects.update(project)).isOne();
        assertThat(projects.countByStorageConfigId(storage.getId())).isOne();
        var bound = configs.selectByIdForUpdate(storage.getId());
        bound.setStatus(EnabledStatus.DISABLED);
        assertThat(configs.update(bound)).isZero();
        bound.setStatus(EnabledStatus.ENABLED);
        bound.setBucket("another-target");
        assertThat(configs.update(bound)).isZero();
        bound.setBucket(storage.getBucket());
        bound.setFirstBoundAt(null);
        bound.setName("renamed");
        assertThat(configs.update(bound)).isOne();
        assertThat(configs.selectById(bound.getId()).getFirstBoundAt()).isNotNull();
    }

    private long createBill(long project, int month, String status) {
        LocalDate start = LocalDate.of(2026, month, 1);
        jdbc.update("""
                INSERT INTO tb_project_bill (project_id,period_type,period_start,period_end,currency,status,
                    total_amount,created_by,updated_by) VALUES (?,'MONTH',?,?,'USD',?,0.01,'user:1','user:1')
                """, project, start, start.plusMonths(1), status);
        return lastId();
    }


    @Test
    void loadsThePublishedMapperContracts() throws ClassNotFoundException {
        var configuration = sessions.getConfiguration();
        for (String entity : List.of("AwsStorageConfig", "StorageProject", "FileFolder", "FileObject",
                "FileOperationTask", "VersionRelease", "VersionReleaseFile", "DownloadRecord",
                "UsageDaily", "BillingPriceRule", "ProjectBill", "ProjectBillDetail")) {
            String mapper = "com.ruoyi.aws.mapper." + entity + "Mapper";
            String insert = entity.equals("StorageProject") ? "insertVerified" : "insert";
            assertThat(configuration.getMappedStatementNames()).contains(mapper + ".selectById",
                    mapper + ".selectList", mapper + "." + insert, mapper + ".update");
            assertThat(configuration.hasMapper(Class.forName(mapper))).as(mapper).isTrue();
        }
    }
}
