-- The caller binds the three dimensions and the rehearsed operation/read source.
SET @probe_migrated = EXISTS (SELECT 1 FROM information_schema.tables
    WHERE table_schema=DATABASE() AND table_name='tb_legacy_release_import');
SET @probe_has_projects = EXISTS (SELECT 1 FROM information_schema.tables
    WHERE table_schema=DATABASE() AND table_name='tb_storage_project');
-- Before V1.2.0 these two tables do not exist. The future import then creates
-- an enabled project for the merchant and there are no existing native slots.
SET @probe_projects = IF(@probe_has_projects,
    'SELECT id,status,legacy_default FROM tb_storage_project WHERE merchant_no=@probe_merchant',
    'SELECT NULL AS id,NULL AS status,FALSE AS legacy_default WHERE FALSE');
SET @probe_slots = IF(@probe_has_projects,
    'SELECT r.release_type,r.version FROM tb_version_release r JOIN selected_project p ON p.id=r.project_id
     WHERE r.status=''PUBLISHED'' AND r.platform=@probe_platform AND r.channel=@probe_channel',
    'SELECT NULL AS release_type,NULL AS version WHERE FALSE');

-- V1.3.0 retains an explicit default even when disabled. Without one it adopts
-- the sole project only if enabled; otherwise it creates an enabled default.
-- Existing published slots win over imports. Within each remaining slot the
-- import picks the newest published legacy row, then highest ID on ties.
SET @probe_query = CONCAT('WITH
projects AS (', @probe_projects, '),
selected_project AS (
    SELECT id,status FROM projects WHERE legacy_default OR
        (NOT @probe_migrated AND status=''ENABLED'' AND (SELECT COUNT(*) FROM projects)=1)
),
native_slots AS (', @probe_slots, '),
legacy_rows AS (
    SELECT c.config_type,c.version,ROW_NUMBER() OVER (
        PARTITION BY c.config_type ORDER BY c.publish_time DESC,c.id DESC) AS import_rank
    FROM tb_version_config c WHERE c.merchant_no=@probe_merchant AND c.platform=@probe_platform
        AND c.channel=@probe_channel AND c.config_type IN (''package'',''hot'')
        AND c.del_flag=''0'' AND c.status=''published''
),
visibility AS (
    SELECT EXISTS(SELECT 1 FROM legacy_rows WHERE version REGEXP ''[^[:space:]]'') AS legacy_ok,
           EXISTS(SELECT 1 FROM selected_project) AS bound,
           NOT EXISTS(SELECT 1 FROM selected_project WHERE status<>''ENABLED'') AS project_open,
           EXISTS(SELECT 1 FROM native_slots WHERE version REGEXP ''[^[:space:]]'') AS native_ok,
           EXISTS(SELECT 1 FROM legacy_rows c WHERE c.import_rank=1 AND c.version REGEXP ''[^[:space:]]''
               AND NOT EXISTS(SELECT 1 FROM native_slots r WHERE r.release_type=c.config_type)) AS import_ok
)
SELECT (EXISTS(SELECT 1 FROM tb_version_merchant m WHERE m.merchant_no=@probe_merchant AND m.status=1 AND m.del_flag=''0'')
    AND CASE
        WHEN @probe_mode=''rollback-legacy'' THEN legacy_ok
        WHEN @probe_mode NOT IN (''upgrade'',''rollback-release'') OR @probe_mode IS NULL THEN FALSE
        WHEN @probe_migrated THEN IF(bound,project_open AND native_ok,legacy_ok)
        ELSE (@probe_mode=''rollback-release'' OR legacy_ok) AND project_open AND (native_ok OR import_ok)
    END) INTO @probe_ready FROM visibility');
PREPARE probe_statement FROM @probe_query;
EXECUTE probe_statement;
DEALLOCATE PREPARE probe_statement;
SELECT @probe_ready;
