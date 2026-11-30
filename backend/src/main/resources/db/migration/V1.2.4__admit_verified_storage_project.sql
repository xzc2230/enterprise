-- Called in the project mapper's transaction; a rejected project insert rolls back its configuration update.
-- Both writes share one mapper entry point, including calls from clients without an ambient transaction.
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
    UPDATE tb_aws_storage_config
       SET first_bound_at = COALESCE(first_bound_at, CURRENT_TIMESTAMP(6)),
           config_version = config_version + 1
     WHERE id = config_id AND config_version = expected_version
       AND status = 'ENABLED' AND probe_cleanup IS NULL;

    IF ROW_COUNT() = 1 THEN
        INSERT INTO tb_storage_project (merchant_no, project_code, project_name, storage_config_id,
            root_prefix, currency, status, legacy_default, created_by, updated_by)
        VALUES (merchant, project_code_value, project_name_value, config_id, root_prefix_value, currency_value,
            COALESCE(status_value, 'ENABLED'), COALESCE(legacy_default_value, FALSE), creator, COALESCE(updater, creator));
        SET project_id = LAST_INSERT_ID();
        SELECT 1 AS admitted;
    ELSEIF NOT EXISTS (SELECT 1 FROM tb_aws_storage_config WHERE id = config_id FOR SHARE) THEN
        SIGNAL SQLSTATE '23000' SET MESSAGE_TEXT = 'A project requires an existing storage configuration';
    ELSE
        SELECT 0 AS admitted;
    END IF;
END//
DELIMITER ;
