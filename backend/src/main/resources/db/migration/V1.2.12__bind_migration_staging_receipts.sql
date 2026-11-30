ALTER TABLE tb_file_publication_location
    MODIFY purpose ENUM('LEGACY','UPLOAD','MIGRATION','INSTALLED','STAGE') NOT NULL,
    ADD source_storage_config_id BIGINT NULL,
    ADD CONSTRAINT fk_publication_stage_source FOREIGN KEY(source_storage_config_id) REFERENCES tb_aws_storage_config(id);

ALTER TABLE tb_file_migration_version
    ADD stage_nonce CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT fk_migration_staging_nonce FOREIGN KEY(stage_nonce) REFERENCES tb_file_publication_location(write_nonce);

UPDATE tb_file_operation_task t
SET result=JSON_REMOVE(result,'$.verified','$.verifiedClaimVersion','$.versionPinsVerified')
WHERE task_type='STORAGE_MIGRATE' AND status='RUNNING' AND COALESCE(result->>'$.switched','false')<>'true'
  AND EXISTS (SELECT 1 FROM tb_file_migration_version v WHERE v.task_id=t.id
    AND v.claim_version=t.claim_version AND v.target_versioned=0 AND v.stage_nonce IS NULL);
