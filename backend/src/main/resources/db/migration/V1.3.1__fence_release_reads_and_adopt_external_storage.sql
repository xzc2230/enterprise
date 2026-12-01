-- Automatic timestamps cover writes through both generations of application code.
ALTER TABLE tb_version_merchant ADD COLUMN cache_revision TIMESTAMP(6) NOT NULL
    DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6);
ALTER TABLE tb_version_config ADD COLUMN cache_revision TIMESTAMP(6) NOT NULL
    DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6);
ALTER TABLE tb_storage_project ADD COLUMN release_generation BIGINT NOT NULL DEFAULT 0;

CREATE TABLE tb_version_release_audit (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    project_id BIGINT NOT NULL,
    release_id BIGINT NOT NULL,
    replacement_release_id BIGINT,
    action ENUM('PUBLISH','OFFLINE','AUTO_RETIRE') NOT NULL,
    prior_status ENUM('DRAFT','PUBLISHED') NOT NULL,
    new_status ENUM('PUBLISHED','OFFLINE') NOT NULL,
    actor VARCHAR(128) NOT NULL,
    occurred_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CHECK ((action='PUBLISH' AND prior_status='DRAFT' AND new_status='PUBLISHED') OR
           (action IN ('OFFLINE','AUTO_RETIRE') AND prior_status='PUBLISHED' AND new_status='OFFLINE')),
    CHECK ((action='AUTO_RETIRE') = (replacement_release_id IS NOT NULL)),
    CHECK (replacement_release_id IS NULL OR replacement_release_id<>release_id),
    FOREIGN KEY (project_id,release_id) REFERENCES tb_version_release(project_id,id),
    FOREIGN KEY (project_id,replacement_release_id) REFERENCES tb_version_release(project_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Same project and endpoint lock order, verified target version and migration pin checks as V1.2.6.
-- A one-time bootstrap from the credential-free import binding can also carry EXTERNAL metadata.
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
