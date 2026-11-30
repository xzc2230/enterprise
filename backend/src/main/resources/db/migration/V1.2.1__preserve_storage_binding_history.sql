-- Use surviving project, inventory and completed-switch evidence. An unexecuted migration
-- may reference a destination that has never been bound and must not pin that destination.
UPDATE tb_aws_storage_config config
JOIN (
    SELECT config_id, MIN(observed_at) AS first_evidence_at
    FROM (
        SELECT storage_config_id AS config_id, IF(binding_version = 0, created_at, updated_at) AS observed_at
          FROM tb_storage_project
        UNION ALL
        SELECT storage_config_id, updated_at FROM tb_file_object
        UNION ALL
        SELECT CAST(COALESCE(payload->>'$.sourceConfigId', payload->>'$.sourceStorageConfigId') AS UNSIGNED), created_at
          FROM tb_file_operation_task
         WHERE task_type = 'STORAGE_MIGRATE' AND result->>'$.switched' = 'true'
        UNION ALL
        SELECT CAST(COALESCE(payload->>'$.targetConfigId', payload->>'$.targetStorageConfigId') AS UNSIGNED), updated_at
          FROM tb_file_operation_task
         WHERE task_type = 'STORAGE_MIGRATE' AND result->>'$.switched' = 'true'
    ) bindings
    GROUP BY config_id
) history ON history.config_id = config.id
SET config.first_bound_at = history.first_evidence_at
WHERE config.first_bound_at IS NULL;
