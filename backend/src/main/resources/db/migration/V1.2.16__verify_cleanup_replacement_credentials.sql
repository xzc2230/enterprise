ALTER TABLE tb_file_publication_location
    ADD cleanup_replacement_generation BIGINT NULL,
    ADD cleanup_replacement_digest BINARY(32) NULL,
    ADD CONSTRAINT ck_file_cleanup_replacement CHECK ((cleanup_replacement_generation IS NULL)=(cleanup_replacement_digest IS NULL)),
    ADD CONSTRAINT fk_file_cleanup_replacement FOREIGN KEY(storage_config_id,cleanup_replacement_generation,cleanup_replacement_digest)
        REFERENCES tb_file_cleanup_route(storage_config_id,route_generation,route_digest);

-- Older collectors selected these ambiguous CLEANED rows implicitly. Keep the watch explicit.
UPDATE tb_file_publication_location SET status='RETIRED',next_retry_at=CURRENT_TIMESTAMP(6)
WHERE status='CLEANED' AND cleanup_scope<>'REFERENCE' AND owner_task_id IS NOT NULL
  AND response_recorded_at IS NULL AND read_etag IS NULL AND BINARY physical_key<>BINARY read_key;
