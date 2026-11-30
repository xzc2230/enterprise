CREATE TABLE tb_file_cleanup_route (
    storage_config_id BIGINT NOT NULL,route_generation BIGINT NOT NULL,destination_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider ENUM('AWS_S3') NOT NULL,verified_account_id CHAR(12),region VARCHAR(64) NOT NULL,bucket VARCHAR(255) NOT NULL,
    endpoint VARCHAR(1024),path_style_access BOOLEAN NOT NULL,kms_key_id VARCHAR(512),
    access_key_ciphertext TEXT NOT NULL,secret_key_ciphertext TEXT NOT NULL,
    route_digest BINARY(32) GENERATED ALWAYS AS (UNHEX(SHA2(CAST(JSON_ARRAY(provider,verified_account_id,region,bucket,
        endpoint,path_style_access,kms_key_id,access_key_ciphertext,secret_key_ciphertext,destination_hash) AS CHAR CHARACTER SET utf8mb4),256))) STORED,
    PRIMARY KEY(storage_config_id,route_generation),
    UNIQUE KEY uq_cleanup_route_digest(storage_config_id,route_generation,route_digest),
    FOREIGN KEY(storage_config_id) REFERENCES tb_aws_storage_config(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE tb_file_publication_location ADD cleanup_route_generation BIGINT NULL, ADD cleanup_route_digest BINARY(32) NULL,
    ADD CONSTRAINT ck_cleanup_route_pin CHECK ((cleanup_route_generation IS NULL)=(cleanup_route_digest IS NULL)),
    ADD CONSTRAINT fk_file_cleanup_route FOREIGN KEY(storage_config_id,cleanup_route_generation,cleanup_route_digest)
        REFERENCES tb_file_cleanup_route(storage_config_id,route_generation,route_digest),
    ADD INDEX ix_cleanup_config_authority(storage_config_id,cleanup_scope,status);

INSERT INTO tb_file_cleanup_route(storage_config_id,route_generation,destination_hash,provider,verified_account_id,region,bucket,endpoint,path_style_access,kms_key_id,access_key_ciphertext,secret_key_ciphertext)
SELECT c.id,c.route_version,SHA2(CAST(JSON_ARRAY(c.provider,c.verified_account_id,c.region,c.bucket,c.endpoint,c.path_style_access,c.kms_key_id) AS CHAR CHARACTER SET utf8mb4),256),c.provider,c.verified_account_id,c.region,c.bucket,c.endpoint,c.path_style_access,c.kms_key_id,c.access_key_ciphertext,c.secret_key_ciphertext
FROM tb_aws_storage_config c WHERE EXISTS (SELECT 1 FROM tb_file_publication_location l WHERE l.storage_config_id=c.id AND l.cleanup_scope<>'REFERENCE');

-- Unbound historical migration targets can have been edited after retirement. Recover only a provable destination.
UPDATE tb_file_publication_location l JOIN tb_file_cleanup_route r ON r.storage_config_id=l.storage_config_id
JOIN tb_aws_storage_config c ON c.id=r.storage_config_id
LEFT JOIN tb_file_operation_task t ON t.id=l.owner_task_id
SET l.cleanup_route_generation=r.route_generation,l.cleanup_route_digest=r.route_digest
WHERE l.cleanup_scope<>'REFERENCE' AND (
    (l.cleanup_scope='FILE_CONTENT' AND c.first_bound_at IS NOT NULL)
    OR (l.cleanup_scope='WRITE_TARGET' AND t.task_type='STORAGE_MIGRATE'
      AND CAST(COALESCE(t.payload->>'$.targetConfigId',t.payload->>'$.targetStorageConfigId') AS UNSIGNED)=c.id
      AND BINARY t.payload->>'$.targetIdentityHash'=BINARY r.destination_hash)
);
UPDATE tb_file_publication_location SET status='REVIEW',next_retry_at=NULL
WHERE cleanup_scope<>'REFERENCE' AND cleanup_route_generation IS NULL AND (status<>'CLEANED' OR cleanup_scope='WRITE_TARGET');

UPDATE tb_file_publication_location l JOIN tb_file_operation_task t ON t.id=l.owner_task_id
SET l.status='RETIRED',l.next_retry_at=CURRENT_TIMESTAMP(6)
WHERE t.task_type='STORAGE_MIGRATE' AND t.result->>'$.retired'='true' AND COALESCE(t.result->>'$.switched','false')<>'true'
    AND l.purpose IN ('STAGE','MIGRATION') AND l.cleanup_scope='WRITE_TARGET' AND l.status IN ('READY','CLEANED') AND NOT EXISTS (SELECT 1 FROM tb_file_object f WHERE f.id=l.file_id AND f.status<>'DELETED' AND f.storage_config_id=l.storage_config_id
        AND (BINARY l.read_key=BINARY COALESCE(f.published_object_key,f.object_key) OR BINARY l.read_key=BINARY COALESCE(f.physical_object_key,f.object_key)));
