package com.ruoyi.aws.schema;

import com.ruoyi.aws.domain.AwsValues.TaskStatus;
import com.ruoyi.aws.domain.FileOperationTask;
import com.ruoyi.aws.mapper.FileOperationTaskMapper;
import com.ruoyi.aws.mapper.StorageProjectMapper;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

abstract class AwsMigrationFixture extends AwsDatabaseFixture {
    protected static final String ACTOR = "user:1";
    @Autowired FileOperationTaskMapper tasks;
    @Autowired StorageProjectMapper projects;

    protected long configVersion(long config) {
        return jdbc.queryForObject("SELECT config_version FROM tb_aws_storage_config WHERE id=?", Long.class, config);
    }

    protected void expireLease(long id) {
        jdbc.update("UPDATE tb_file_operation_task SET lease_until=NOW(6) - INTERVAL 1 SECOND WHERE id=?", id);
    }

    protected void claim(long id, long version, String worker) {
        Instant now = Instant.now();
        assertThat(tasks.claim(id, version, now, now.plusSeconds(90), worker)).isOne();
    }

    protected FileOperationTask migration(long project, long source, long target, long version) {
        String payload = "{\"sourceConfigId\":%d,\"targetConfigId\":%d,\"bindingVersion\":%d}"
                .formatted(source, target, version);
        return task(project, "STORAGE_MIGRATE", "PENDING", payload);
    }

    protected FileOperationTask task(long project, String type, String status) {
        return task(project, type, status, "{}");
    }

    protected FileOperationTask task(long project, String type, String status, String payload) {
        FileOperationTask row = new FileOperationTask();
        row.setProjectId(project);
        row.setMerchantNo(projects.selectById(project).getMerchantNo());
        row.setTaskType(type);
        row.setOperation(type);
        row.setSubjectId(ACTOR);
        row.setKeyHash(UUID.randomUUID().toString().replace("-", "").repeat(2));
        row.setPayloadHash("b".repeat(64));
        row.setPayload(payload);
        row.setStatus(TaskStatus.valueOf(status));
        row.setCreatedBy(ACTOR);
        tasks.insert(row);
        return row;
    }
}
