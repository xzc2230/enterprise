-- Reserve every historical config ID, even when no sealed release import exists.
-- /version/config IDs exclusively use this mapping; /api/aws/releases keeps native IDs.
CREATE TABLE tb_version_config_api_id (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    release_id BIGINT NULL UNIQUE,
    legacy_config_id BIGINT NULL UNIQUE,
    FOREIGN KEY (release_id) REFERENCES tb_version_release(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT INTO tb_version_config_api_id(id,release_id,legacy_config_id)
SELECT c.id,i.release_id,c.id FROM tb_version_config c
LEFT JOIN tb_legacy_release_import i ON i.config_id=c.id ORDER BY c.id;
-- Retain sealed historical identities even if their original source row was removed.
INSERT INTO tb_version_config_api_id(id,release_id,legacy_config_id)
SELECT i.config_id,i.release_id,i.config_id FROM tb_legacy_release_import i
LEFT JOIN tb_version_config_api_id m ON m.id=i.config_id WHERE m.id IS NULL ORDER BY i.config_id;
INSERT INTO tb_version_config_api_id(release_id)
SELECT r.id FROM tb_version_release r LEFT JOIN tb_version_config_api_id m ON m.release_id=r.id
WHERE m.id IS NULL ORDER BY r.id;

-- Draft deletion preserves IDs, sealed import receipts and audit history.
ALTER TABLE tb_version_release ADD COLUMN deleted_at TIMESTAMP(6) NULL,
    ADD COLUMN deleted_by VARCHAR(128) NULL;
