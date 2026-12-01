-- The source ID is a permanent receipt. A replay must never re-link a historical file
-- or re-publish a release that administrators have since edited or taken offline.
CREATE TABLE IF NOT EXISTS tb_legacy_release_import (
    config_id BIGINT PRIMARY KEY,
    release_id BIGINT NOT NULL UNIQUE,
    source_md5 VARCHAR(64),
    source_size BIGINT,
    FOREIGN KEY (release_id) REFERENCES tb_version_release(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

DROP TEMPORARY TABLE IF EXISTS release_project_import;
DROP TEMPORARY TABLE IF EXISTS release_config_import;
START TRANSACTION;
SET @release_import_actor='service:legacy-release-import';
-- Preserve an explicit default. A sole enabled project also gives an unambiguous
-- home to the merchant's old data, without introducing a second storage binding.
UPDATE tb_storage_project p
JOIN (SELECT merchant_no,MIN(id) AS project_id FROM tb_storage_project
      GROUP BY merchant_no HAVING COUNT(*)=1) sole ON sole.project_id=p.id
JOIN tb_version_merchant m ON m.merchant_no=p.merchant_no AND m.del_flag='0'
SET p.legacy_default=TRUE,p.updated_by=@release_import_actor
WHERE p.status='ENABLED' AND NOT p.legacy_default;
CREATE TEMPORARY TABLE release_project_import AS
SELECT m.id,m.merchant_no,UUID() AS nonce
FROM tb_version_merchant m LEFT JOIN tb_storage_project p ON p.legacy_merchant=m.merchant_no
WHERE p.id IS NULL AND m.del_flag='0';

-- A merchant with no unambiguous compatibility project gets a dedicated
-- external-only binding. It has no AWS credentials and cannot issue S3 operations.
INSERT INTO tb_aws_storage_config(name,region,bucket,access_key_ciphertext,secret_key_ciphertext,
    status,first_bound_at,config_version,membership_version,created_by,updated_by)
SELECT CONCAT('Legacy external ',nonce),'us-east-1',CONCAT('legacy-',nonce),'','',
    'DISABLED',CURRENT_TIMESTAMP(6),1,1,@release_import_actor,@release_import_actor FROM release_project_import;
INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,
    currency,status,legacy_default,created_by,updated_by)
SELECT m.merchant_no,CONCAT('legacy-',m.nonce),'Legacy versions',s.id,CONCAT('legacy/',m.id),
    'USD','ENABLED',TRUE,@release_import_actor,@release_import_actor
FROM release_project_import m JOIN tb_aws_storage_config s ON s.name=CONCAT('Legacy external ',m.nonce)
    AND s.created_by=@release_import_actor;

INSERT INTO tb_file_folder(project_id,folder_name,path_cache,depth,status,created_by,updated_by)
SELECT p.id,'/','/',0,'ACTIVE',@release_import_actor,@release_import_actor FROM tb_storage_project p
LEFT JOIN tb_file_folder f ON f.root_project=p.id WHERE p.legacy_default AND f.id IS NULL;
INSERT INTO tb_file_operation_task(merchant_no,project_id,task_type,operation,subject_id,key_hash,payload_hash,payload,
    status,effective_month,currency,created_by,updated_by)
SELECT p.merchant_no,p.id,'CURRENCY_CHANGE','project.currency',@release_import_actor,SHA2('initial',256),
    SHA2(p.currency,256),JSON_OBJECT('month',DATE_FORMAT(UTC_DATE(),'%Y-%m-01'),'currency',p.currency),
    'SUCCEEDED',DATE_FORMAT(UTC_DATE(),'%Y-%m-01'),p.currency,@release_import_actor,@release_import_actor
FROM tb_storage_project p JOIN release_project_import m ON m.merchant_no=p.legacy_merchant;

-- If the old table contains concurrent publications, retain all rows. Pick the most
-- recently published source, breaking ties by ID, unless a native release already owns the slot.
CREATE TEMPORARY TABLE release_config_import AS
SELECT c.*,p.id AS project_id,p.storage_config_id,f.id AS folder_id,UUID() AS nonce,
       IF(c.config_type='package',c.download_url,c.manifest_url) AS source_url,
       CASE WHEN c.status='published' AND (published.id IS NOT NULL OR
            ROW_NUMBER() OVER (PARTITION BY p.id,c.platform,c.channel,c.config_type,c.status
                               ORDER BY c.publish_time DESC,c.id DESC)>1) THEN 'OFFLINE'
            ELSE UPPER(c.status) END AS target_status
FROM tb_version_config c JOIN tb_storage_project p ON p.legacy_merchant=c.merchant_no
JOIN tb_file_folder f ON f.root_project=p.id
LEFT JOIN tb_legacy_release_import imported ON imported.config_id=c.id
LEFT JOIN tb_version_release published ON published.project_id=p.id AND published.platform=c.platform
    AND published.channel=c.channel AND published.release_type=c.config_type AND published.status='PUBLISHED'
WHERE c.del_flag='0' AND imported.config_id IS NULL AND c.config_type IN ('package','hot')
    AND c.status IN ('draft','published','offline');

INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,origin,external_url,
    size_bytes,md5,status,created_by,updated_by)
SELECT project_id,folder_id,storage_config_id,CONCAT('legacy-',id,'-',nonce),'EXTERNAL',source_url,
    IF(file_size>=0,file_size,NULL),IF(CHAR_LENGTH(file_md5)<=32,file_md5,NULL),'AVAILABLE',
    @release_import_actor,@release_import_actor FROM release_config_import WHERE source_url IS NOT NULL;
INSERT INTO tb_version_release(release_no,project_id,merchant_no,platform,channel,release_type,version,min_version,
    force_update,redirect_to_store,title,content,status,publish_time,created_by,updated_by)
SELECT CONCAT('legacy-',nonce),project_id,merchant_no,platform,channel,config_type,version,min_version,
    force_update,COALESCE(redirect_to_store,FALSE),title,content,target_status,publish_time,
    COALESCE(NULLIF(create_by,''),@release_import_actor),COALESCE(NULLIF(update_by,''),@release_import_actor)
FROM release_config_import;
INSERT INTO tb_version_release_file(release_id,file_id,file_role,project_id,sort_order,required_flag,created_by,updated_by)
SELECT r.id,f.id,IF(c.config_type='package','PACKAGE','MANIFEST'),c.project_id,0,TRUE,@release_import_actor,@release_import_actor
FROM release_config_import c JOIN tb_version_release r ON r.release_no=CONCAT('legacy-',c.nonce)
JOIN tb_file_object f ON f.project_id=c.project_id AND f.folder_id=c.folder_id
    AND f.active_name=CONCAT('legacy-',c.id,'-',c.nonce);
INSERT INTO tb_legacy_release_import(config_id,release_id,source_md5,source_size)
SELECT c.id,r.id,c.file_md5,c.file_size FROM release_config_import c
JOIN tb_version_release r ON r.release_no=CONCAT('legacy-',c.nonce);
COMMIT;
DROP TEMPORARY TABLE release_project_import;
DROP TEMPORARY TABLE release_config_import;
