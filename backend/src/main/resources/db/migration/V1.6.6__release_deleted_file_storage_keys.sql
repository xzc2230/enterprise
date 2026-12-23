-- Keep the original S3 address for audit. Only completed deletions release the key.
-- A NULL slot allows historical rows to share the address without reserving it.
ALTER TABLE tb_file_object
    ADD COLUMN storage_key_slot TINYINT GENERATED ALWAYS AS (IF(status = 'DELETED', NULL, 1)) VIRTUAL,
    ADD UNIQUE KEY uq_file_reserved_key (storage_config_id, object_key, storage_key_slot),
    DROP INDEX uq_file_key;
