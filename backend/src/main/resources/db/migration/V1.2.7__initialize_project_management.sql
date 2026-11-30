-- Projects admitted before the management API may not have a root or an initial currency receipt.
INSERT INTO tb_file_folder(project_id, folder_name, path_cache, depth, status, created_by, updated_by)
SELECT p.id, '/', '/', 0, 'ACTIVE', 'service:project-upgrade', 'service:project-upgrade'
FROM tb_storage_project p LEFT JOIN tb_file_folder root ON root.root_project = p.id
WHERE root.id IS NULL;

SET @project_upgrade_timezone = @@session.time_zone;
SET SESSION time_zone = '+00:00';
INSERT INTO tb_file_operation_task(merchant_no, project_id, task_type, operation, subject_id, key_hash,
    payload_hash, payload, status, effective_month, currency, created_by, updated_by)
SELECT p.merchant_no, p.id, 'CURRENCY_CHANGE', 'project.currency', 'service:project-upgrade',
    SHA2(p.first_month, 256), SHA2(CONCAT(p.first_month, '/', p.currency), 256),
    JSON_OBJECT('month',p.first_month,'currency',p.currency), 'SUCCEEDED', p.first_month, p.currency,
    'service:project-upgrade', 'service:project-upgrade'
FROM (SELECT id, merchant_no, currency, DATE_FORMAT(created_at, '%Y-%m-01') AS first_month
      FROM tb_storage_project) p
LEFT JOIN tb_file_operation_task history ON history.project_id = p.id AND history.effective_month = p.first_month
WHERE history.id IS NULL;
SET SESSION time_zone = @project_upgrade_timezone;
