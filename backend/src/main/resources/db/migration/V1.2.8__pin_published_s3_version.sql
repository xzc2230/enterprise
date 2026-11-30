ALTER TABLE tb_file_object ADD COLUMN object_version_id VARCHAR(1024) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NULL AFTER etag;

CREATE TABLE tb_file_migration_version (
    task_id BIGINT NOT NULL,
    claim_version BIGINT NOT NULL,
    file_id BIGINT NOT NULL,
    source_version VARCHAR(1024) COLLATE utf8mb4_bin,
    target_version VARCHAR(1024) COLLATE utf8mb4_bin,
    target_etag VARCHAR(256) COLLATE utf8mb4_bin NOT NULL,
    PRIMARY KEY (task_id,claim_version,file_id),
    FOREIGN KEY (task_id) REFERENCES tb_file_operation_task(id) ON DELETE CASCADE,
    FOREIGN KEY (file_id) REFERENCES tb_file_object(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Preserve precisely the version that existing successful confirmation receipts published on this binding.
UPDATE tb_file_object f
JOIN tb_storage_project p ON p.id=f.project_id AND p.storage_config_id=f.storage_config_id
JOIN tb_file_operation_task s ON s.project_id=f.project_id AND s.business_id=f.id
    AND s.task_type='UPLOAD_INIT' AND s.operation='UPLOAD_INIT' AND s.result->>'$.stage'='AVAILABLE'
JOIN tb_file_operation_task c ON c.id=CAST(s.result->>'$.commandId' AS UNSIGNED) AND c.project_id=f.project_id
    AND c.task_type='UPLOAD_CONFIRM' AND c.status='SUCCEEDED'
SET f.object_version_id=s.result->>'$.version',
    c.result=JSON_SET(c.result,'$.file.objectVersionId',s.result->>'$.version')
WHERE f.origin='S3' AND s.payload->>'$.objectKey'=BINARY f.object_key
    AND CAST(s.payload->>'$.bindingVersion' AS UNSIGNED)=p.binding_version
    AND (s.payload->'$.storageConfigId' IS NULL OR CAST(s.payload->>'$.storageConfigId' AS UNSIGNED)=f.storage_config_id)
    AND JSON_TYPE(s.result->'$.version')='STRING' AND CHAR_LENGTH(s.result->>'$.version') BETWEEN 1 AND 1024
    AND s.result->>'$.etag'=BINARY f.etag AND c.result->>'$.file.etag'=BINARY f.etag;
