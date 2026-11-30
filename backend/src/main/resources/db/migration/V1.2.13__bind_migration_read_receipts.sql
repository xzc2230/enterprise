ALTER TABLE tb_file_migration_version
    ADD read_nonce CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD invalidated_at TIMESTAMP(6) NULL,
    ADD CONSTRAINT fk_migration_read_nonce FOREIGN KEY(read_nonce) REFERENCES tb_file_publication_location(write_nonce);

-- Each managed read key includes its globally unique nonce. Bind only the exact previous receipt.
UPDATE tb_file_migration_version v
JOIN tb_file_publication_location stage ON stage.write_nonce=v.stage_nonce AND stage.purpose='STAGE'
JOIN tb_file_publication_location reading ON reading.file_id=v.file_id AND reading.storage_config_id=stage.storage_config_id
    AND reading.owner_task_id=v.task_id AND reading.owner_generation=v.claim_version AND reading.purpose='MIGRATION'
    AND reading.status='READY' AND reading.response_recorded_at IS NOT NULL AND reading.object_modified_at IS NOT NULL
    AND reading.response_generation<=reading.owner_generation
    AND BINARY reading.physical_key=BINARY v.target_physical_key AND BINARY reading.physical_etag=BINARY v.target_physical_etag
    AND (BINARY reading.physical_version <=> BINARY v.target_physical_version) AND BINARY reading.read_key=BINARY v.target_read_key
    AND BINARY reading.read_etag=BINARY v.target_etag AND (BINARY reading.read_version <=> BINARY v.target_version)
    AND BINARY SUBSTRING_INDEX(SUBSTRING_INDEX(reading.read_key,'/',-2),'/',1)=BINARY reading.write_nonce
SET v.read_nonce=reading.write_nonce
WHERE v.target_versioned=0;

-- An immutable provider version may be both the physical object and the read address. Identify its existing ledger row.
UPDATE tb_file_publication_location
SET write_nonce=UUID()
WHERE purpose='MIGRATION' AND write_nonce IS NULL AND BINARY physical_key=BINARY read_key
    AND physical_version IS NOT NULL AND BINARY physical_version<>BINARY 'null';

UPDATE tb_file_migration_version v
JOIN tb_file_operation_task t ON t.id=v.task_id
JOIN tb_file_publication_location reading ON reading.file_id=v.file_id AND reading.purpose='MIGRATION'
    AND reading.owner_task_id=v.task_id AND reading.owner_generation=v.claim_version
    AND reading.storage_config_id=CAST(COALESCE(t.payload->>'$.targetStorageConfigId',t.payload->>'$.targetConfigId') AS UNSIGNED)
    AND BINARY reading.physical_key=BINARY v.target_physical_key AND BINARY reading.physical_etag=BINARY v.target_physical_etag
    AND BINARY reading.physical_version=BINARY v.target_physical_version AND BINARY reading.read_key=BINARY v.target_read_key
    AND BINARY reading.read_etag=BINARY v.target_etag AND BINARY reading.read_version=BINARY v.target_version
SET v.read_nonce=reading.write_nonce
WHERE v.target_versioned=1;

-- Leave switched receipts replayable. Unprovable active mappings must be verified by a fresh claim.
UPDATE tb_file_migration_version v
JOIN tb_file_operation_task t ON t.id=v.task_id AND t.claim_version=v.claim_version
SET v.invalidated_at=CURRENT_TIMESTAMP(6),
    t.result=JSON_REMOVE(t.result,'$.verified','$.verifiedClaimVersion','$.versionPinsVerified')
WHERE (v.target_versioned=0 OR v.stage_nonce IS NOT NULL) AND v.read_nonce IS NULL AND t.status='RUNNING'
  AND COALESCE(t.result->>'$.switched','false')<>'true';
