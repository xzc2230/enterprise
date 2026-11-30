ALTER TABLE tb_file_object ADD COLUMN published_object_key VARCHAR(1024) COLLATE utf8mb4_bin NULL AFTER object_version_id;

-- Old copy rows logged without versioning evidence must be re-verified by the current owner.
ALTER TABLE tb_file_migration_version ADD COLUMN target_versioned BOOLEAN NULL AFTER target_version;

-- A legacy verification cannot authorize a cutover under the strengthened inventory rule.
UPDATE tb_file_operation_task SET result=JSON_REMOVE(result,'$.versionPinsVerified','$.verified','$.verifiedClaimVersion')
WHERE task_type='STORAGE_MIGRATE' AND status='RUNNING' AND COALESCE(result->>'$.switched','false')<>'true';
