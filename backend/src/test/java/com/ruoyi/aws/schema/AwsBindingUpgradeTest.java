package com.ruoyi.aws.schema;

import com.ruoyi.testsupport.MySqlRedisTestSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AwsBindingUpgradeTest extends MySqlRedisTestSupport {
    @Test
    void migrationBackfillsSurvivingEvidenceOfBindingsAndPreservesExistingTimestamps() {
        String schema = "binding_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        String url = mysql().getJdbcUrl().replace("/" + mysql().getDatabaseName(), "/" + schema);
        var source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "createDatabaseIfNotExist=true",
                "root", mysql().getPassword());
        Flyway.configure().dataSource(source).target("1.2.0").load().migrate();
        var db = new JdbcTemplate(source);
        db.update("INSERT INTO tb_version_merchant(merchant_no) VALUES ('upgrade')");
        for (int id = 1; id <= 4; id++) {
            db.update("""
                    INSERT INTO tb_aws_storage_config(id, name, region, bucket, access_key_ciphertext,
                        secret_key_ciphertext, created_by, updated_by) VALUES (?, 'cfg','r','b','x','y','actor','actor')
                    """, id);
        }
        db.update("UPDATE tb_aws_storage_config SET first_bound_at='2020-01-01' WHERE id=4");
        db.update("""
                INSERT INTO tb_storage_project(id, merchant_no, project_code, project_name, storage_config_id,
                    binding_version, root_prefix, currency, created_by, updated_by)
                VALUES (1,'upgrade','app','App',1,1,'app/','USD','actor','actor')
                """);
        db.update("""
                INSERT INTO tb_file_operation_task(merchant_no, project_id, task_type, operation, subject_id, key_hash,
                    payload_hash, payload, result, status, created_by, updated_by)
                VALUES ('upgrade',1,'STORAGE_MIGRATE','migrate','user:1',REPEAT('a',64),REPEAT('b',64),
                        JSON_OBJECT('sourceConfigId',2,'targetConfigId',1),JSON_OBJECT('switched',true),
                        'SUCCEEDED','actor','actor')
                """);
        Flyway.configure().dataSource(source).target("1.2.2").load().migrate();
        String nonce = UUID.randomUUID().toString();
        String exactKey = ".file-center/credential-check/" + nonce;
        db.update("""
                    UPDATE tb_aws_storage_config SET last_test_result='CLEANUP_PENDING',probe_cleanup=JSON_OBJECT(
                        'status','CLEANUP_PENDING','configId',3,'projectId',NULL,'root','','key',?,'nonce',?,
                        'pathMonth','2026-01','owner','previous-owner','subject','user:1','requestId','old-request',
                        'accountId','123456789012','acknowledgedVersion','put-version',
                        'versions',JSON_ARRAY('old-version'),'deleteMarkers',JSON_ARRAY('old-marker')) WHERE id=3
                    """,exactKey,nonce);
        Flyway.configure().dataSource(source).target("1.2.7").load().migrate();
        db.update("""
                INSERT INTO tb_file_object(id,project_id,folder_id,storage_config_id,display_name,object_key,origin,
                        size_bytes,etag,sha256,status,created_by,updated_by)
                SELECT 101,1,id,1,'prior.zip','key-101','S3',5,'prior-etag',REPEAT('a',64),'AVAILABLE','user:1','user:1'
                FROM tb_file_folder WHERE root_project=1
                """);
        db.update("""
                INSERT INTO tb_file_operation_task(id,merchant_no,project_id,business_id,task_type,operation,subject_id,
                    key_hash,payload_hash,payload,result,status,created_by,updated_by)
                VALUES (102,'upgrade',1,101,'UPLOAD_CONFIRM','UPLOAD_CONFIRM','user:1',REPEAT('e',64),REPEAT('a',64),
                    JSON_OBJECT(),JSON_OBJECT('file',JSON_OBJECT('etag','prior-etag')),'SUCCEEDED','user:1','user:1'),
                    (103,'upgrade',1,101,'UPLOAD_INIT','UPLOAD_INIT','user:1',REPEAT('d',64),REPEAT('a',64),
                    JSON_OBJECT('storageConfigId',1,'bindingVersion',1,'objectKey','key-101'),
                    JSON_OBJECT('stage','AVAILABLE','etag','prior-etag','version','original-version','commandId',102),
                    'SUCCEEDED','user:1','user:1')
                """);
        Flyway.configure().dataSource(source).load().migrate();
        assertThat(db.queryForObject("SELECT object_version_id FROM tb_file_object WHERE id=101",String.class))
                .isEqualTo("original-version");
        assertThat(db.queryForObject("SELECT result->>'$.file.objectVersionId' FROM tb_file_operation_task WHERE id=102",String.class))
                .isEqualTo("original-version");
        assertThat(db.queryForObject("SELECT probe_cleanup->>'$.entries[0].key' FROM tb_aws_storage_config WHERE id=3",String.class))
                .isEqualTo(exactKey);
        assertThat(db.queryForObject("SELECT CAST(probe_cleanup AS CHAR) FROM tb_aws_storage_config WHERE id=3",String.class))
                .contains("CLEANUP_PENDING","old-marker","old-version","put-version","destinationFingerprint","configVersion");

        assertThat(db.queryForObject("SELECT COUNT(*) FROM tb_file_folder WHERE root_project=1",Integer.class))
                .as("old projects retain a usable root after project management is enabled").isOne();
        assertThat(db.queryForList("SELECT currency FROM tb_file_operation_task WHERE project_id=1 AND task_type='CURRENCY_CHANGE'",String.class))
                .containsExactly("USD");

        assertThat(db.queryForList("SELECT id FROM tb_aws_storage_config WHERE first_bound_at IS NOT NULL ORDER BY id", Long.class))
                .containsExactly(1L, 2L, 4L);
        assertThat(db.queryForObject("SELECT YEAR(first_bound_at) FROM tb_aws_storage_config WHERE id=4", Integer.class))
                .isEqualTo(2020);
    }
}
