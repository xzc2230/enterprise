ALTER TABLE tb_aws_storage_config ADD COLUMN probe_progress JSON NULL;

-- Preserve legacy write intents until their exact keys survive reconciliation.
UPDATE tb_aws_storage_config SET probe_cleanup=JSON_OBJECT(
    'state','CLEANUP_PENDING','configId',id,'configVersion',config_version,'destinationFingerprint',SHA2(CAST(JSON_ARRAY(provider,verified_account_id,region,bucket,endpoint,path_style_access,kms_key_id) AS CHAR CHARACTER SET utf8mb4),256),
    'nonce',probe_cleanup->>'$.nonce','owner',probe_cleanup->>'$.owner','actor',probe_cleanup->>'$.subject',
    'requestId',probe_cleanup->>'$.requestId','account',probe_cleanup->>'$.accountId','createdAt',0,
    'expiresAt',CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3))*1000 AS SIGNED)+90000,
    'entries',JSON_ARRAY(JSON_OBJECT('projectId',probe_cleanup->'$.projectId','root',probe_cleanup->>'$.root',
      'key',probe_cleanup->>'$.key','nonce',probe_cleanup->>'$.nonce','month',probe_cleanup->>'$.pathMonth',
      'acknowledgedVersion',probe_cleanup->'$.acknowledgedVersion','versions',probe_cleanup->'$.versions',
      'deleteMarkers',probe_cleanup->'$.deleteMarkers')))
WHERE probe_cleanup IS NOT NULL;
