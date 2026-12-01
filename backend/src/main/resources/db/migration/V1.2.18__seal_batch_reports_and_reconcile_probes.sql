ALTER TABLE tb_file_cleanup_grant_verification ADD protocol_version SMALLINT NOT NULL DEFAULT 2;

CREATE TABLE tb_storage_probe_review (
    storage_config_id BIGINT NOT NULL,journal_nonce CHAR(36) CHARACTER SET ascii NOT NULL,entry_nonce CHAR(36) CHARACTER SET ascii NOT NULL,
    actor VARCHAR(128) NOT NULL,evidence JSON NOT NULL,recorded_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(storage_config_id,journal_nonce,entry_nonce),FOREIGN KEY(storage_config_id) REFERENCES tb_aws_storage_config(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE tb_file_checksum_receipt (
    file_id BIGINT NOT NULL,storage_config_id BIGINT NOT NULL,nonce VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    artifact ENUM('JOB','MANIFEST','CSV') NOT NULL,evidence JSON NOT NULL,created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY(file_id,storage_config_id,nonce,artifact),FOREIGN KEY(file_id) REFERENCES tb_file_object(id),
    FOREIGN KEY(storage_config_id) REFERENCES tb_aws_storage_config(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
