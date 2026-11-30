-- Preserve previous generations for audit. A new authorization and capability proof makes the grant usable.
CREATE TABLE tb_file_cleanup_grant_verification (
    storage_config_id BIGINT NOT NULL, route_generation BIGINT NOT NULL, verified_by VARCHAR(128) NOT NULL,
    verified_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6), verified_scope JSON NOT NULL,
    PRIMARY KEY(storage_config_id,route_generation), UNIQUE KEY uq_grant_timestamp(storage_config_id,route_generation,verified_at),
    FOREIGN KEY(storage_config_id,route_generation) REFERENCES tb_file_cleanup_route(storage_config_id,route_generation)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE tb_file_publication_location ADD cleanup_replacement_verified_at TIMESTAMP(6) NULL,
    ADD CONSTRAINT fk_location_cleanup_verification FOREIGN KEY(storage_config_id,cleanup_replacement_generation,cleanup_replacement_verified_at)
        REFERENCES tb_file_cleanup_grant_verification(storage_config_id,route_generation,verified_at);
