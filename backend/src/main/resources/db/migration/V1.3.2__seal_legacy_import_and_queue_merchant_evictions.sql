-- V1.3.0 commits its entire source selection and one receipt per imported row
-- in one transaction. Those receipts are the exact cutover snapshot, including
-- on installations which have accepted deprecated admin writes since V1.3.0.
CREATE TABLE tb_legacy_release_snapshot (
    config_id BIGINT UNIQUE,
    release_id BIGINT NOT NULL UNIQUE,
    release_no VARCHAR(64) PRIMARY KEY,
    UNIQUE KEY uq_legacy_snapshot_pair (config_id,release_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO tb_legacy_release_snapshot(config_id,release_id,release_no)
SELECT i.config_id,r.id,r.release_no FROM tb_version_release r
LEFT JOIN tb_legacy_release_import i ON i.release_id=r.id
WHERE i.config_id IS NOT NULL OR LEFT(r.release_no,7)='legacy-';
-- A pre-existing operator-assigned reserved number remains valid. Its NULL
-- config_id distinguishes it from the committed source IDs of the importer.

CREATE TABLE tb_legacy_release_cutover (
    singleton TINYINT PRIMARY KEY CHECK (singleton=1),
    last_imported_id BIGINT,
    imported_count BIGINT NOT NULL,
    sealed_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT INTO tb_legacy_release_cutover(singleton,last_imported_id,imported_count)
SELECT 1,MAX(config_id),COUNT(config_id) FROM tb_legacy_release_snapshot;

ALTER TABLE tb_legacy_release_import ADD CONSTRAINT fk_import_snapshot
    FOREIGN KEY (config_id,release_id) REFERENCES tb_legacy_release_snapshot (config_id,release_id);
-- Fail closed even if a pre-cutover copy of the original import SQL is invoked.
-- Native publications use ordinary UUIDs and retain their original write path.
ALTER TABLE tb_version_release
    ADD COLUMN legacy_import_no VARCHAR(64) GENERATED ALWAYS AS
        (IF(LEFT(release_no,7)='legacy-',release_no,NULL)) STORED,
    ADD CONSTRAINT fk_release_cutover FOREIGN KEY (legacy_import_no) REFERENCES tb_legacy_release_snapshot(release_no);

-- The archived importer can also designate an existing project or create one
-- for a new merchant without any version configurations. Seal that operation too.
CREATE TABLE tb_legacy_release_project_snapshot (
    merchant_no VARCHAR(32) NOT NULL,
    project_code VARCHAR(64) NOT NULL,
    PRIMARY KEY (merchant_no,project_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT INTO tb_legacy_release_project_snapshot(merchant_no,project_code)
SELECT merchant_no,project_code FROM tb_storage_project WHERE legacy_default OR created_by='service:legacy-release-import';
ALTER TABLE tb_storage_project
    ADD COLUMN legacy_import_code VARCHAR(64) GENERATED ALWAYS AS
        (IF(legacy_default AND (created_by='service:legacy-release-import' OR updated_by='service:legacy-release-import'),project_code,NULL)) STORED,
    ADD CONSTRAINT fk_project_import_cutover FOREIGN KEY (merchant_no,legacy_import_code)
        REFERENCES tb_legacy_release_project_snapshot(merchant_no,project_code);

DELIMITER //
CREATE PROCEDURE replay_legacy_release_import()
SQL SECURITY INVOKER READS SQL DATA
BEGIN
    DECLARE sealed_count BIGINT;
    SELECT imported_count INTO sealed_count FROM tb_legacy_release_cutover WHERE singleton=1;
    IF sealed_count IS NULL OR sealed_count<>(SELECT COUNT(config_id) FROM tb_legacy_release_snapshot) OR
       sealed_count<>(SELECT COUNT(*) FROM tb_legacy_release_import) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Legacy release import receipt mismatch';
    END IF;
    SELECT sealed_count AS imported_count;
END//
DELIMITER ;

-- A fallback merchant can exist before its first project. Preserve the existing
-- project foreign keys for every operation except these two merchant-scoped jobs.
ALTER TABLE tb_file_operation_task MODIFY COLUMN project_id BIGINT NULL,
    ADD CONSTRAINT chk_project_or_legacy_cache CHECK (
        project_id IS NOT NULL OR (task_type='CACHE_EVICT' AND operation IN ('legacy.config.evict','legacy.merchant.evict'))
    );
