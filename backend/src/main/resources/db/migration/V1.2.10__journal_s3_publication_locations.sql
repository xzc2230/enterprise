ALTER TABLE tb_file_object
    ADD physical_object_key VARCHAR(1024) COLLATE utf8mb4_bin NULL,
    ADD physical_etag VARCHAR(256) COLLATE utf8mb4_bin NULL,
    ADD physical_version VARCHAR(1024) COLLATE utf8mb4_bin NULL;

UPDATE tb_file_object SET physical_object_key=COALESCE(published_object_key,object_key),
    physical_etag=etag,physical_version=object_version_id WHERE origin='S3';
UPDATE tb_file_object f JOIN tb_file_operation_task s ON s.project_id=f.project_id AND s.business_id=f.id
    AND s.task_type='UPLOAD_INIT' AND s.result->>'$.stage'='AVAILABLE'
    AND s.payload->>'$.objectKey'=BINARY f.object_key
    AND s.payload->>'$.storageConfigId'=f.storage_config_id
    AND s.result->>'$.publishedKey'=BINARY f.published_object_key
    JOIN tb_storage_project p ON p.id=f.project_id AND p.binding_version=s.payload->>'$.bindingVersion'
SET f.physical_object_key=f.object_key,f.physical_etag=s.result->>'$.etag',
    f.physical_version=IF(JSON_TYPE(s.result->'$.version')='STRING',s.result->>'$.version',NULL);

ALTER TABLE tb_file_migration_version
    ADD target_physical_key VARCHAR(1024) COLLATE utf8mb4_bin NULL,
    ADD target_physical_etag VARCHAR(256) COLLATE utf8mb4_bin NULL,
    ADD target_physical_version VARCHAR(1024) COLLATE utf8mb4_bin NULL,
    ADD target_read_key VARCHAR(1024) COLLATE utf8mb4_bin NULL;
UPDATE tb_file_operation_task SET result=JSON_REMOVE(result,'$.versionPinsVerified','$.verified','$.verifiedClaimVersion')
WHERE task_type='STORAGE_MIGRATE' AND status='RUNNING' AND COALESCE(result->>'$.switched','false')<>'true';

CREATE TABLE tb_file_publication_location (
    file_id BIGINT NOT NULL, storage_config_id BIGINT NOT NULL, operation_hash CHAR(64) CHARACTER SET ascii NOT NULL,
    physical_key VARCHAR(1024) COLLATE utf8mb4_bin NOT NULL,physical_version VARCHAR(1024) COLLATE utf8mb4_bin,
    physical_etag VARCHAR(256) COLLATE utf8mb4_bin NOT NULL, read_key VARCHAR(1024) COLLATE utf8mb4_bin NOT NULL,
    read_version VARCHAR(1024) COLLATE utf8mb4_bin,read_etag VARCHAR(256) COLLATE utf8mb4_bin,
    purpose ENUM('LEGACY','UPLOAD','MIGRATION','INSTALLED') NOT NULL, owner_task_id BIGINT NULL,owner_generation BIGINT NULL,
    status ENUM('PLANNED','READY','REVIEW','RETIRED','CLEANED') NOT NULL DEFAULT 'PLANNED',
    failures INT NOT NULL DEFAULT 0,next_retry_at TIMESTAMP(6) NULL,
    PRIMARY KEY(file_id,storage_config_id,operation_hash), KEY ix_publication_owner(owner_task_id,owner_generation,file_id),
    KEY ix_publication_work(purpose,status,next_retry_at,file_id),
    FOREIGN KEY(file_id) REFERENCES tb_file_object(id), FOREIGN KEY(storage_config_id) REFERENCES tb_aws_storage_config(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
