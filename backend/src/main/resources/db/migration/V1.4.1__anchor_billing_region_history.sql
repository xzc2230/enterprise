-- Binding generations distinguish a rollback writer's unjournaled change from
-- a stable binding. Capture the pre-upgrade upper time bound without advancing it.
ALTER TABLE tb_storage_project ADD COLUMN meter_binding_receipts JSON NOT NULL DEFAULT (JSON_OBJECT());
UPDATE tb_storage_project p JOIN tb_aws_storage_config c ON c.id=p.storage_config_id
SET p.meter_binding_receipts=JSON_OBJECT('anchor',JSON_OBJECT('version',p.binding_version,
    'region',c.region,'prior',p.meter_prior_regions,
    'micros',CAST(UNIX_TIMESTAMP(p.updated_at)*1000000 AS SIGNED))),p.updated_at=p.updated_at
WHERE p.binding_version>0;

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
            p.meter_binding_receipts=JSON_SET(p.meter_binding_receipts,CONCAT('$."',expected_binding,'"'),
               JSON_OBJECT('source',original.region,'target',destination.region,
                 'micros',CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(6))*1000000 AS SIGNED))),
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
