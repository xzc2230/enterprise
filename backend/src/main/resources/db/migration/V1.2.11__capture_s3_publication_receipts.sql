ALTER TABLE tb_file_publication_location
    ADD write_nonce CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD response_generation BIGINT NULL,
    ADD response_recorded_at TIMESTAMP(6) NULL,
    ADD object_modified_at TIMESTAMP(6) NULL,
    ADD UNIQUE KEY uq_file_publication_nonce (write_nonce);
