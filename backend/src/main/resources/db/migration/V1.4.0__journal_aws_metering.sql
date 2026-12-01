-- A file has one billable interval. Recycling and restoring preserve it.
-- Confirmation, reconciliation failure and purge record the exact endpoints.
ALTER TABLE tb_file_object
    ADD COLUMN meter_available_at TIMESTAMP(6) NULL,
    ADD COLUMN meter_ended_at TIMESTAMP(6) NULL,
    ADD INDEX ix_meter_file(project_id,meter_available_at,meter_ended_at);
UPDATE tb_file_object SET meter_available_at=CURRENT_TIMESTAMP(6) WHERE status IN ('AVAILABLE','RECYCLED');

ALTER TABLE tb_storage_project
    ADD COLUMN meter_first_day DATE NOT NULL DEFAULT (UTC_DATE()),
    ADD COLUMN meter_next_day DATE NOT NULL DEFAULT (UTC_DATE()),
    ADD COLUMN meter_prior_regions JSON NOT NULL DEFAULT (JSON_OBJECT()),
    ADD INDEX ix_meter_next(meter_next_day,id);

CREATE TABLE tb_aws_bill_work (
    project_id BIGINT NOT NULL, period_start DATE NOT NULL,
    kind ENUM('USAGE','DAY','MONTH') NOT NULL,
    status ENUM('PENDING','DONE','RETRY','ALERT') NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0, due_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    error_code VARCHAR(64), PRIMARY KEY(project_id,period_start,kind),
    INDEX ix_bill_due(kind,status,due_at),
    FOREIGN KEY(project_id) REFERENCES tb_storage_project(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE tb_aws_price_write_lock (singleton TINYINT PRIMARY KEY) ENGINE=InnoDB;
INSERT INTO tb_aws_price_write_lock VALUES(1);

CREATE TABLE tb_aws_bill_audit (
    id BIGINT PRIMARY KEY AUTO_INCREMENT, project_id BIGINT NOT NULL, bill_id BIGINT NOT NULL,
    operator_id VARCHAR(128) NOT NULL, operation ENUM('RECALCULATE','FREEZE') NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii, previous_amount DECIMAL(20,8) NOT NULL,
    receipt JSON NOT NULL, previous_details JSON NOT NULL,
    created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP(6) NOT NULL,
    UNIQUE KEY uq_bill_request(project_id,operator_id,operation,request_hash),
    FOREIGN KEY(bill_id) REFERENCES tb_project_bill(id)
) ENGINE=InnoDB;

DROP PROCEDURE rebind_empty_storage_project;
DELIMITER //
CREATE PROCEDURE rebind_empty_storage_project(
    IN project_id_value BIGINT, IN source_id BIGINT, IN target_id BIGINT, IN expected_binding BIGINT,
    IN expected_config BIGINT, IN actor VARCHAR(128)
)
SQL SECURITY INVOKER
MODIFIES SQL DATA
rebind: BEGIN
    DECLARE external_bootstrap BOOLEAN DEFAULT FALSE;
    IF source_id = target_id OR NOT EXISTS (SELECT 1 FROM tb_storage_project
        WHERE id = project_id_value AND storage_config_id = source_id AND binding_version = expected_binding FOR UPDATE) THEN
        SELECT 0 AS rebound;
        LEAVE rebind;
    END IF;
    -- Acquire endpoint locks in primary-key order before the locking pin check.
    IF NOT EXISTS (SELECT 1 FROM tb_aws_storage_config WHERE id = LEAST(source_id, target_id) FOR UPDATE) THEN
        SELECT 0 AS rebound;
        LEAVE rebind;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM tb_aws_storage_config WHERE id = GREATEST(source_id, target_id) FOR UPDATE) THEN
        SELECT 0 AS rebound;
        LEAVE rebind;
    END IF;
    SELECT p.legacy_default AND p.binding_version=0 AND p.created_by='service:legacy-release-import'
           AND original.created_by='service:legacy-release-import' AND original.status='DISABLED'
           AND original.access_key_ciphertext='' AND original.secret_key_ciphertext=''
      INTO external_bootstrap FROM tb_storage_project p
      JOIN tb_aws_storage_config original ON original.id=p.storage_config_id
      WHERE p.id=project_id_value FOR SHARE;
    UPDATE tb_storage_project p
      JOIN tb_aws_storage_config original ON original.id = source_id
      JOIN tb_aws_storage_config destination ON destination.id = target_id
       SET p.meter_prior_regions=JSON_INSERT(p.meter_prior_regions,CONCAT('$."',UTC_DATE(),'"'),original.region),
            p.storage_config_id = target_id, p.binding_version = p.binding_version + 1, p.updated_by = actor,
           original.first_bound_at = COALESCE(original.first_bound_at, CURRENT_TIMESTAMP(6)),
           destination.first_bound_at = COALESCE(destination.first_bound_at, CURRENT_TIMESTAMP(6)),
           original.config_version = original.config_version + 1, original.membership_version = original.membership_version + 1,
           destination.config_version = destination.config_version + 1, destination.membership_version = destination.membership_version + 1
     WHERE p.id = project_id_value AND destination.status = 'ENABLED' AND destination.config_version = expected_config
       AND original.probe_cleanup IS NULL AND destination.probe_cleanup IS NULL
       AND NOT EXISTS (SELECT 1 FROM active_storage_migration_pins
                       WHERE source_config_id IN (source_id, target_id) OR target_config_id IN (source_id, target_id) FOR SHARE)
       AND NOT EXISTS (SELECT 1 FROM tb_file_operation_task t
                        WHERE t.project_id = p.id AND t.task_type = 'STORAGE_MIGRATE' AND t.status = 'RUNNING'
                          AND (t.lease_until > CURRENT_TIMESTAMP(6) OR t.result->>'$.verified' = 'true') FOR SHARE)
       AND NOT EXISTS (SELECT 1 FROM tb_file_object WHERE project_id=project_id_value
                       AND (NOT external_bootstrap OR origin<>'EXTERNAL' OR storage_config_id<>source_id) FOR SHARE)
       AND NOT EXISTS (SELECT 1 FROM tb_file_operation_task t WHERE external_bootstrap AND t.project_id=p.id
                       AND t.task_type='STORAGE_MIGRATE' AND t.status IN ('PENDING','RUNNING','RETRY','ALERT')
                       AND COALESCE(t.result->>'$.retired','false')='false' FOR SHARE)
       AND NOT EXISTS (SELECT 1 FROM tb_project_bill WHERE project_id = project_id_value);
    IF ROW_COUNT() = 0 THEN
        SELECT 0 AS rebound;
        LEAVE rebind;
    END IF;
    IF external_bootstrap THEN
        UPDATE tb_file_object SET storage_config_id=target_id,updated_by=actor
          WHERE project_id=project_id_value AND storage_config_id=source_id AND origin='EXTERNAL';
    END IF;
    SELECT 1 AS rebound;
END//
DELIMITER ;
