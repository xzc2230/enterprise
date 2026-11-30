ALTER TABLE tb_file_publication_location
    ADD cleanup_scope ENUM('REFERENCE','WRITE_TARGET','FILE_CONTENT') NOT NULL DEFAULT 'REFERENCE';
ALTER TABLE tb_file_object
    ADD cleanup_via_migration_receipts BOOLEAN NOT NULL DEFAULT FALSE;

-- A same-key migration alias observes another object's version. It never writes that address.
UPDATE tb_file_publication_location SET cleanup_scope='FILE_CONTENT'
WHERE purpose IN ('UPLOAD','LEGACY','INSTALLED');
UPDATE tb_file_publication_location SET cleanup_scope='WRITE_TARGET'
WHERE purpose IN ('MIGRATION','STAGE') AND write_nonce IS NOT NULL
  AND (purpose='STAGE' OR BINARY read_key<>BINARY physical_key)
  AND (read_etag IS NULL OR (response_recorded_at IS NOT NULL AND response_generation IS NOT NULL));
UPDATE tb_file_publication_location SET status='REVIEW',next_retry_at=NULL
WHERE cleanup_scope='REFERENCE' AND (purpose='STAGE' OR (purpose='MIGRATION' AND BINARY read_key<>BINARY physical_key))
  AND status<>'CLEANED';

-- Installed addresses follow their original target write receipts, including installations from before location journaling.
CREATE TEMPORARY TABLE migrated_read_location AS
SELECT v.file_id,CAST(COALESCE(t.payload->>'$.targetConfigId',t.payload->>'$.targetStorageConfigId') AS UNSIGNED) AS storage_config_id,
       v.target_read_key,v.target_version,v.target_etag
FROM tb_file_migration_version v JOIN tb_file_operation_task t ON t.id=v.task_id
WHERE t.task_type='STORAGE_MIGRATE' AND t.result->>'$.switched'='true';
ALTER TABLE migrated_read_location ADD INDEX ix_migrated_read_file(file_id,storage_config_id);

UPDATE tb_file_publication_location l JOIN migrated_read_location m ON m.file_id=l.file_id AND m.storage_config_id=l.storage_config_id
    AND (m.target_read_key IS NULL OR BINARY l.read_key=BINARY m.target_read_key)
    AND (BINARY l.read_version <=> BINARY m.target_version) AND BINARY l.read_etag=BINARY m.target_etag
SET l.cleanup_scope='REFERENCE' WHERE l.purpose='INSTALLED';
UPDATE tb_file_object f JOIN migrated_read_location m ON m.file_id=f.id AND m.storage_config_id=f.storage_config_id
    AND (m.target_read_key IS NULL OR BINARY COALESCE(f.published_object_key,f.object_key)=BINARY m.target_read_key)
    AND (BINARY f.object_version_id <=> BINARY m.target_version) AND BINARY f.etag=BINARY m.target_etag
SET f.cleanup_via_migration_receipts=TRUE;
DROP TEMPORARY TABLE migrated_read_location;

ALTER TABLE tb_file_publication_location ADD CONSTRAINT ck_migration_cleanup_authority CHECK (
    purpose NOT IN ('MIGRATION','STAGE') OR cleanup_scope='REFERENCE'
    OR (cleanup_scope='WRITE_TARGET' AND write_nonce IS NOT NULL
        AND (purpose='STAGE' OR BINARY read_key<>BINARY physical_key)
        AND (read_etag IS NULL OR (response_recorded_at IS NOT NULL AND response_generation IS NOT NULL)))
);
