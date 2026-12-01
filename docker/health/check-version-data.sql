-- The caller binds the UTF-8 merchant/platform/channel to session variables.
-- Resolve the same source as the public reader without modifying production data.
SET @probe_native = EXISTS (SELECT 1 FROM information_schema.tables
    WHERE table_schema = DATABASE() AND table_name = 'tb_legacy_release_import');
SET @probe_legacy_match = 'EXISTS (SELECT 1 FROM tb_version_config c
    WHERE c.merchant_no=m.merchant_no AND c.platform=@probe_platform AND c.channel=@probe_channel
      AND c.config_type IN (''package'',''hot'') AND c.status=''published'' AND c.del_flag=''0'' AND c.version<>'''')';
SET @probe_match = IF(@probe_native, CONCAT('((p.id IS NULL AND ', @probe_legacy_match,
    ') OR (p.status=''ENABLED'' AND EXISTS (SELECT 1 FROM tb_version_release r
     WHERE r.project_id=p.id AND r.platform=@probe_platform AND r.channel=@probe_channel
       AND r.status=''PUBLISHED'' AND r.version<>'''')))'), @probe_legacy_match);
SET @probe_query = CONCAT('SELECT EXISTS (SELECT 1 FROM tb_version_merchant m ',
    IF(@probe_native,'LEFT JOIN tb_storage_project p ON p.legacy_merchant=m.merchant_no ',''),
    'WHERE m.merchant_no=@probe_merchant AND m.status=1 AND m.del_flag=''0'' AND ', @probe_match, ') INTO @probe_ready');
PREPARE probe_statement FROM @probe_query;
EXECUTE probe_statement;
DEALLOCATE PREPARE probe_statement;
SELECT @probe_ready;
