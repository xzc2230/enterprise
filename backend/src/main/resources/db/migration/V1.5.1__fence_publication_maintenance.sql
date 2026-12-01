ALTER TABLE tb_file_publication_location
    ADD maintenance_generation BIGINT NOT NULL DEFAULT 0,
    ADD maintenance_until TIMESTAMP(6) NULL,
    ADD maintenance_binding BIGINT NULL,
    ADD maintenance_route VARCHAR(100) NULL;
