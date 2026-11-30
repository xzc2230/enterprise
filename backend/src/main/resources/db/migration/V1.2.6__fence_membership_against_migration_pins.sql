-- Existing migration payloads pin config_version. Its value at cutover becomes the initial route generation.
ALTER TABLE tb_aws_storage_config
    ADD COLUMN membership_version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN route_version BIGINT GENERATED ALWAYS AS (config_version - membership_version) VIRTUAL;
ALTER TABLE tb_file_operation_task ADD COLUMN target_route_version BIGINT NULL;

CREATE ALGORITHM=MERGE SQL SECURITY INVOKER VIEW active_storage_migration_pins AS
SELECT id, COALESCE(payload->'$.sourceConfigId', payload->'$.sourceStorageConfigId') AS source_config_id,
           COALESCE(payload->'$.targetConfigId', payload->'$.targetStorageConfigId') AS target_config_id
FROM tb_file_operation_task
WHERE task_type = 'STORAGE_MIGRATE' AND status IN ('PENDING','RUNNING','RETRY','ALERT')
  AND COALESCE(result->>'$.retired', 'false') = 'false';

DROP PROCEDURE admit_storage_project;
DELIMITER //
CREATE PROCEDURE admit_storage_project(
    IN config_id BIGINT, IN expected_version BIGINT,
    IN merchant VARCHAR(32), IN project_code_value VARCHAR(64), IN project_name_value VARCHAR(128),
    IN root_prefix_value VARCHAR(512), IN currency_value CHAR(3), IN status_value VARCHAR(16),
    IN legacy_default_value BOOLEAN, IN creator VARCHAR(128), IN updater VARCHAR(128), OUT project_id BIGINT
)
SQL SECURITY INVOKER
MODIFIES SQL DATA
BEGIN
    -- Enqueue holds shared endpoint locks. Acquire the conflicting lock before inspecting current pins,
    -- including when the caller established its repeatable-read snapshot before the task committed.
    IF NOT EXISTS (SELECT 1 FROM tb_aws_storage_config WHERE id = config_id FOR UPDATE) THEN
        SIGNAL SQLSTATE '23000' SET MESSAGE_TEXT = 'A project requires an existing storage configuration';
    END IF;
    UPDATE tb_aws_storage_config
       SET first_bound_at = COALESCE(first_bound_at, CURRENT_TIMESTAMP(6)),
           config_version = config_version + 1, membership_version = membership_version + 1
     WHERE id = config_id AND config_version = expected_version AND status = 'ENABLED' AND probe_cleanup IS NULL
       AND NOT EXISTS (SELECT 1 FROM active_storage_migration_pins
                       WHERE source_config_id = config_id OR target_config_id = config_id FOR SHARE);
    IF ROW_COUNT() = 1 THEN
        INSERT INTO tb_storage_project (merchant_no, project_code, project_name, storage_config_id,
            root_prefix, currency, status, legacy_default, created_by, updated_by)
        VALUES (merchant, project_code_value, project_name_value, config_id, root_prefix_value, currency_value,
            COALESCE(status_value, 'ENABLED'), COALESCE(legacy_default_value, FALSE), creator, COALESCE(updater, creator));
        SET project_id = LAST_INSERT_ID();
        SELECT 1 AS admitted;
    ELSE
        SELECT 0 AS admitted;
    END IF;
END//

CREATE PROCEDURE rebind_empty_storage_project(
    IN project_id_value BIGINT, IN source_id BIGINT, IN target_id BIGINT, IN expected_binding BIGINT,
    IN expected_config BIGINT, IN actor VARCHAR(128)
)
SQL SECURITY INVOKER
MODIFIES SQL DATA
rebind: BEGIN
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
    UPDATE tb_storage_project p
      JOIN tb_aws_storage_config original ON original.id = source_id
      JOIN tb_aws_storage_config destination ON destination.id = target_id
       SET p.storage_config_id = target_id, p.binding_version = p.binding_version + 1, p.updated_by = actor,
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
       AND NOT EXISTS (SELECT 1 FROM tb_file_object WHERE project_id = project_id_value)
       AND NOT EXISTS (SELECT 1 FROM tb_project_bill WHERE project_id = project_id_value);
    SELECT IF(ROW_COUNT() > 0, 1, 0) AS rebound;
END//
DELIMITER ;
