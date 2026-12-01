package com.ruoyi.aws.schema;

import com.ruoyi.testsupport.MySqlRedisTestSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AwsBindingUpgradeTest extends MySqlRedisTestSupport {
    private static void bindReplacement(JdbcTemplate db,int generation) {
        db.update("""
                UPDATE tb_file_publication_location l JOIN tb_file_cleanup_route r ON r.storage_config_id=l.storage_config_id
                JOIN tb_file_cleanup_grant_verification g ON g.storage_config_id=r.storage_config_id AND g.route_generation=r.route_generation
                SET l.cleanup_replacement_generation=r.route_generation,l.cleanup_replacement_digest=r.route_digest,
                    l.cleanup_replacement_verified_at=g.verified_at WHERE l.owner_task_id=105 AND r.route_generation=?
                """,generation);
    }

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
        Flyway.configure().dataSource(source).target("1.2.13").load().migrate();
        db.update("""
                INSERT INTO tb_file_object(id,project_id,folder_id,storage_config_id,display_name,object_key,origin,
                    size_bytes,etag,object_version_id,published_object_key,sha256,status,created_by,updated_by)
                SELECT 104,1,id,1,'mapped.zip','source-104','S3',7,'mapped-etag','mapped-version','mapped-key',
                    REPEAT('a',64),'AVAILABLE','actor','actor' FROM tb_file_folder WHERE root_project=1
                """);
        db.update("""
                INSERT INTO tb_file_migration_version(task_id,claim_version,file_id,target_version,target_etag,target_versioned,
                    target_read_key,target_physical_key,target_physical_version,target_physical_etag)
                SELECT id,1,104,'mapped-version','mapped-etag',TRUE,'mapped-key','mapped-key','mapped-version','mapped-etag'
                FROM tb_file_operation_task WHERE project_id=1 AND task_type='STORAGE_MIGRATE'
                """);
        db.update("""
                INSERT INTO tb_file_publication_location(file_id,storage_config_id,operation_hash,physical_key,physical_etag,
                    physical_version,read_key,read_version,read_etag,purpose,status,write_nonce,response_recorded_at,response_generation)
                VALUES (104,1,REPEAT('a',64),'mapped-key','mapped-etag','mapped-version','mapped-key','mapped-version','mapped-etag',
                            'INSTALLED','READY',NULL,NULL,NULL),
                       (104,1,REPEAT('b',64),'mapped-key','other-etag','other-version','mapped-key',NULL,NULL,
                            'MIGRATION','REVIEW',UUID(),NULL,NULL),
                       (104,1,REPEAT('c',64),'source-104','source-etag',NULL,'stage-key','stage-version','stage-etag',
                            'STAGE','READY',UUID(),CURRENT_TIMESTAMP(6),1)
                """);
        Flyway.configure().dataSource(source).target("1.2.14").load().migrate();
        db.update("UPDATE tb_file_publication_location SET status='CLEANED' WHERE operation_hash=REPEAT('c',64)");
        db.update("""
                INSERT INTO tb_file_operation_task(id,merchant_no,project_id,task_type,operation,subject_id,key_hash,payload_hash,
                    payload,result,status,created_by,updated_by)
                SELECT 105,'upgrade',1,'STORAGE_MIGRATE','copy-105','service:worker',REPEAT('a',64),REPEAT('b',64),
                    JSON_OBJECT('targetStorageConfigId',c.id,'targetIdentityHash',SHA2(CAST(JSON_ARRAY(c.provider,c.verified_account_id,
                      c.region,c.bucket,c.endpoint,c.path_style_access,c.kms_key_id) AS CHAR CHARACTER SET utf8mb4),256)),
                    JSON_OBJECT('retired',true),'ALERT','actor','actor' FROM tb_aws_storage_config c WHERE c.id=2
                """);
        db.update("""
                INSERT INTO tb_file_publication_location(file_id,storage_config_id,operation_hash,physical_key,physical_etag,read_key,
                    read_etag,purpose,status,owner_task_id,owner_generation,write_nonce,response_recorded_at,response_generation,cleanup_scope)
                VALUES(104,2,REPEAT('d',64),'source-104','source-etag','tenant/a/retired-target','retired-etag','STAGE','READY',105,1,
                     UUID(),CURRENT_TIMESTAMP(6),1,'WRITE_TARGET')
                """);
        Flyway.configure().dataSource(source).target("1.2.17").load().migrate();
        String exact="{\"projectId\":1,\"bindingVersion\":1,\"prefix\":\"tenant/a/\",\"exactDirectory\":true}";
        for (int generation:java.util.List.of(901,902)) {
            db.update("""
                    INSERT INTO tb_file_cleanup_route(storage_config_id,route_generation,destination_hash,provider,verified_account_id,region,bucket,
                        endpoint,path_style_access,kms_key_id,access_key_ciphertext,secret_key_ciphertext)
                    SELECT storage_config_id,?,destination_hash,provider,verified_account_id,region,bucket,endpoint,path_style_access,kms_key_id,
                        'replacement-access','usable-replacement' FROM tb_file_cleanup_route WHERE storage_config_id=2 LIMIT 1
                    """,generation);
            db.update("INSERT INTO tb_file_cleanup_grant_verification(storage_config_id,route_generation,verified_by,verified_scope) VALUES (2,?,'actor',?)",
                    generation,generation==901?"["+exact+"]":"["+exact+","+exact.replace("true","false")+"]");
        }
        bindReplacement(db,901);
        Flyway.configure().dataSource(source).load().migrate();
        var mybatis=new org.apache.ibatis.session.Configuration(new org.apache.ibatis.mapping.Environment("migration",
                new org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory(),source));
        mybatis.setMapUnderscoreToCamelCase(true);
        String mapperPath="mapper/aws/AwsStorageConfigMapper.xml";
        new org.apache.ibatis.builder.xml.XMLMapperBuilder(getClass().getClassLoader().getResourceAsStream(mapperPath),mybatis,mapperPath,mybatis.getSqlFragments()).parse();
        try(var session=new org.apache.ibatis.session.SqlSessionFactoryBuilder().build(mybatis).openSession(true)) {
            var routes=session.getMapper(com.ruoyi.aws.mapper.AwsStorageConfigMapper.class);
            long original=db.queryForObject("SELECT cleanup_route_generation FROM tb_file_publication_location WHERE owner_task_id=105",Long.class);
            assertThat(routes.selectCleanupRoute(2,original).getSecretKeyCiphertext()).isEqualTo("y");
            // The original key has been revoked. The collector needs a previously installed usable replacement.
            assertThat(routes.selectCleanupReplacement(104,2,"d".repeat(64),original)).isNotNull()
                    .extracting(com.ruoyi.aws.domain.AwsStorageConfig::getSecretKeyCiphertext).isEqualTo("usable-replacement");
            var locations=new com.ruoyi.aws.service.PublicationLocations(null,null,null,routes,db,
                    new org.springframework.jdbc.datasource.DataSourceTransactionManager(source));
            var attempted=new java.util.ArrayList<String>();
            java.util.function.Consumer<com.ruoyi.aws.domain.AwsStorageConfig> cleanup=route->{
                attempted.add(route.getSecretKeyCiphertext());
                if ("y".equals(route.getSecretKeyCiphertext()))
                    throw software.amazon.awssdk.services.s3.model.S3Exception.builder().statusCode(403).build();
            };
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(locations,"withCleanupCredentials",104L,2L,"d".repeat(64),original,cleanup);
            assertThat(attempted).containsExactly("y","usable-replacement");
            bindReplacement(db,902);
            session.clearCache();
            assertThat(routes.selectCleanupReplacement(104,2,"d".repeat(64),original)).isNull();
        }
        assertThat(db.queryForObject("SELECT status='REVIEW' AND cleanup_route_generation IS NULL FROM tb_file_publication_location WHERE operation_hash=REPEAT('c',64)",Boolean.class)).isTrue();
        assertThat(db.queryForObject("""
                SELECT l.status='RETIRED' AND l.next_retry_at<=CURRENT_TIMESTAMP(6) AND r.bucket='b'
                FROM tb_file_publication_location l JOIN tb_file_cleanup_route r ON r.storage_config_id=l.storage_config_id
                    AND r.route_generation=l.cleanup_route_generation WHERE l.owner_task_id=105
                """,Boolean.class)).isTrue();
        org.assertj.core.api.Assertions.assertThatThrownBy(()->db.update("UPDATE tb_file_cleanup_route SET bucket='redirected' WHERE storage_config_id=2"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(()->db.update("UPDATE tb_file_cleanup_route SET secret_key_ciphertext='replacement' WHERE storage_config_id=2"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(db.queryForList("SELECT cleanup_via_migration_receipts FROM tb_file_object WHERE id IN (101,104) ORDER BY id",Boolean.class))
                .containsExactly(false,true);
        assertThat(db.queryForList("SELECT cleanup_scope FROM tb_file_publication_location WHERE file_id=104 AND storage_config_id=1 ORDER BY operation_hash",String.class))
                .containsExactly("REFERENCE","REFERENCE","WRITE_TARGET");
        org.assertj.core.api.Assertions.assertThatThrownBy(()->db.update("""
                UPDATE tb_file_publication_location SET cleanup_scope='WRITE_TARGET'
                WHERE file_id=104 AND purpose='MIGRATION'
                """)).isInstanceOf(org.springframework.dao.DataAccessException.class);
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
