package com.ruoyi.aws.service;

import org.junit.jupiter.api.Test;
import org.flywaydb.core.Flyway;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class VersionApiCompatibilityTest extends ProjectHttpFixture {
    private static final String VERSION="/api/v1/version";

    @Test void lockContentionStillChecksDisabledMerchant() throws Exception {
        var redis=org.mockito.Mockito.mock(com.ruoyi.common.core.redis.RedisCache.class);
        var redisson=org.mockito.Mockito.mock(org.redisson.api.RedissonClient.class);
        var lock=org.mockito.Mockito.mock(org.redisson.api.RLock.class);
        org.mockito.Mockito.when(redisson.getLock(org.mockito.ArgumentMatchers.anyString())).thenReturn(lock);
        var cache=new com.ruoyi.version.service.VersionCacheService(redis,redisson,new org.springframework.mock.env.MockEnvironment());
        org.assertj.core.api.Assertions.assertThatThrownBy(()->cache.getOrLoad(merchant,"ios","stable",
                com.ruoyi.version.domain.vo.ClientVersionResponse::new,()->true))
                .isInstanceOfSatisfying(com.ruoyi.common.exception.ServiceException.class,e->assertThat(e.getCode()).isEqualTo(40401));
    }

    @Test void upgradeRetainsOldTableAndReplayingNeverResurrectsAnOfflinedRelease() {
        String url=mysql().getJdbcUrl().replace("/"+mysql().getDatabaseName(),"/release_"+merchant);
        var source=new DriverManagerDataSource(url+(url.contains("?")?"&":"?")+"createDatabaseIfNotExist=true",
                "root",mysql().getPassword());
        var db=new JdbcTemplate(source);
        Flyway.configure().dataSource(source).target("1.2.19").load().migrate();
        db.update("INSERT INTO tb_version_merchant(merchant_no) VALUES ('legacy'),('empty')");
        db.update("""
                INSERT INTO tb_version_config(merchant_no,platform,channel,config_type,version,download_url,manifest_url,status)
                VALUES ('legacy','ios','stable','package','1','/old',NULL,'published'),
                       ('legacy','ios','stable','hot','2',NULL,'/hot','draft')
                """);
        assertThat(deploymentProbe(db,"legacy","ios","stable")).isTrue();
        assertThat(deploymentProbe(db,"empty","ios","stable")).isFalse();
        Flyway.configure().dataSource(source).target("1.3.1").load().migrate();
        // Existing release numbers were unrestricted before this seal.
        db.update("""
                INSERT INTO tb_version_release(release_no,project_id,merchant_no,platform,channel,release_type,version,status,created_by,updated_by)
                SELECT 'legacy-operator',id,merchant_no,'ios','other','package','history','DRAFT','operator','operator'
                FROM tb_storage_project WHERE legacy_merchant='legacy'
                """);
        db.update("""
                INSERT INTO tb_version_config(merchant_no,platform,channel,config_type,version,download_url,status)
                VALUES ('legacy','ios','other','package','late-before-seal','/later','published')
                """);
        Flyway.configure().dataSource(source).load().migrate();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM tb_storage_project WHERE legacy_default",Long.class)).isEqualTo(2);
        var mybatis=new org.apache.ibatis.session.Configuration(new org.apache.ibatis.mapping.Environment("upgrade",
                new org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory(),source));
        String mapperPath="mapper/version/VersionConfigMapper.xml";
        new org.apache.ibatis.builder.xml.XMLMapperBuilder(getClass().getClassLoader().getResourceAsStream(mapperPath),
                mybatis,mapperPath,mybatis.getSqlFragments()).parse();
        try(var session=new org.apache.ibatis.session.SqlSessionFactoryBuilder().build(mybatis).openSession()) {
            var mapper=session.getMapper(com.ruoyi.version.mapper.VersionConfigMapper.class);
            var imported=mapper.selectClientReleases("legacy",mapper.clientSource("legacy"),"ios","stable");
            assertThat(imported).hasSize(1);
            assertThat(imported.getFirst().getVersion()).isEqualTo("1");
            assertThat(imported.getFirst().getDownloadUrl()).isEqualTo("/old");
            assertThat(imported.getFirst().getFileSize()).isNull();
        }
        db.update("UPDATE tb_version_release SET status='OFFLINE' WHERE status='PUBLISHED'");
        assertThat(deploymentProbe(db,"legacy","ios","stable")).isFalse();
        db.update("""
                INSERT INTO tb_version_config(merchant_no,platform,channel,config_type,version,download_url,status)
                VALUES ('legacy','ios','after','package','late-after-seal','/later','published')
                """);
        // A manual run of the historical bytes must also fail closed if a new row exists.
        var historical=new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1.3.0__migrate_version_configs_to_releases.sql"));
        org.assertj.core.api.Assertions.assertThatThrownBy(()->historical.execute(source)).hasStackTraceContaining("fk_release_cutover");
        assertThat(db.queryForList("SELECT status FROM tb_version_release ORDER BY version",String.class)).containsExactly("OFFLINE","DRAFT","DRAFT");
        assertThat(db.queryForObject("CALL replay_legacy_release_import()",Long.class)).isEqualTo(2);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM tb_version_config",Long.class)).isEqualTo(4);
        assertThat(db.queryForList("SELECT external_url FROM tb_file_object WHERE origin='EXTERNAL' ORDER BY external_url",String.class))
                .containsExactly("/hot","/old");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM tb_version_release_file WHERE active",Long.class)).isEqualTo(2);
        db.update("DELETE FROM tb_version_config WHERE version LIKE 'late-%'");
        db.update("INSERT INTO tb_version_merchant(merchant_no) VALUES ('post-cutover-empty')");
        org.assertj.core.api.Assertions.assertThatThrownBy(()->historical.execute(source)).hasStackTraceContaining("fk_project_import_cutover");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM tb_storage_project WHERE merchant_no='post-cutover-empty'",Long.class)).isZero();
        assertThat(db.queryForObject("CALL replay_legacy_release_import()",Long.class)).isEqualTo(2);
    }

    @Test void deploymentPreflightMatchesEnabledMerchantAndThePublishedDimension() {
        jdbc.update("""
                INSERT INTO tb_version_config(merchant_no,platform,channel,config_type,version,min_version,download_url,status)
                VALUES (?,'ios','café/release','package','1','1','/package','published')
                """,merchant);
        assertThat(deploymentProbe(jdbc,merchant,"IOS","café/release")).isTrue();
        assertThat(deploymentProbe(jdbc,merchant,"ios","missing")).isFalse();
        jdbc.update("UPDATE tb_version_merchant SET status=0 WHERE merchant_no=?",merchant);
        assertThat(deploymentProbe(jdbc,merchant,"ios","café/release")).isFalse();
    }

    @Test void upgradeProjectsBothSourcesBeforeDrainAndRollbackUsesTheRehearsedSource() {
        String url=mysql().getJdbcUrl().replace("/"+mysql().getDatabaseName(),"/probe_"+merchant);
        var source=new DriverManagerDataSource(url+(url.contains("?")?"&":"?")+"createDatabaseIfNotExist=true","root",mysql().getPassword());
        var db=new JdbcTemplate(source);
        Flyway.configure().dataSource(source).target("1.0.0").load().migrate();
        db.update("INSERT INTO tb_version_merchant(merchant_no) VALUES ('canary')");
        db.update("""
                INSERT INTO tb_version_config(merchant_no,platform,channel,config_type,version,download_url,status)
                VALUES ('canary','ios','stable','package','old','/old','published')
                """);
        assertThat(deploymentProbe(db,"canary","ios","stable","upgrade")).isTrue();
        Flyway.configure().dataSource(source).target("1.2.19").load().migrate();
        db.update("""
                INSERT INTO tb_aws_storage_config(name,region,bucket,access_key_ciphertext,secret_key_ciphertext,created_by,updated_by)
                VALUES ('canary','us-east-1','canary','','','fixture','fixture')
                """);
        db.update("""
                INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,
                    currency,status,legacy_default,created_by,updated_by)
                SELECT 'canary','p','P',id,'canary/p','USD','DISABLED',TRUE,'fixture','fixture' FROM tb_aws_storage_config
                """);
        assertThat(deploymentProbe(db,"canary","ios","stable","rollback-legacy")).isTrue();
        assertThat(deploymentProbe(db,"canary","ios","stable","upgrade")).isFalse();
        db.update("UPDATE tb_storage_project SET legacy_default=FALSE");
        // An undesignated disabled singleton instead gets a new enabled compatibility project.
        assertThat(deploymentProbe(db,"canary","ios","stable","upgrade")).isTrue();
        db.update("""
                INSERT INTO tb_version_config(merchant_no,platform,channel,config_type,version,download_url,status,publish_time)
                VALUES ('canary','ios','stable','package',' ','/latest','published',CURRENT_TIMESTAMP)
                """);
        assertThat(deploymentProbe(db,"canary","ios","stable","upgrade")).isFalse();
        db.update("UPDATE tb_version_config SET status='offline' WHERE download_url='/latest'");
        db.update("UPDATE tb_storage_project SET status='ENABLED'");
        db.update("""
                INSERT INTO tb_version_release(release_no,project_id,merchant_no,platform,channel,release_type,version,status,created_by,updated_by)
                SELECT 'native',id,'canary','ios','stable','package','','PUBLISHED','fixture','fixture' FROM tb_storage_project
                """);
        // A native publication owns the selected singleton's slot; V1.3.0 would import the old package offline.
        assertThat(deploymentProbe(db,"canary","ios","stable","upgrade")).isFalse();
        db.update("""
                INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,
                    currency,status,legacy_default,created_by,updated_by)
                SELECT 'canary','q','Q',id,'canary/q','USD','DISABLED',FALSE,'fixture','fixture' FROM tb_aws_storage_config
                """);
        // Two undesignated projects imply a new empty compatibility project; the native slot belongs elsewhere.
        assertThat(deploymentProbe(db,"canary","ios","stable","upgrade")).isTrue();
        db.update("UPDATE tb_storage_project SET legacy_default=TRUE WHERE project_code='p'");
        assertThat(deploymentProbe(db,"canary","ios","stable","upgrade")).isFalse();
        db.update("UPDATE tb_version_release SET version='native'");
        assertThat(deploymentProbe(db,"canary","ios","stable","upgrade")).isTrue();
        db.update("UPDATE tb_storage_project SET status='DISABLED' WHERE project_code='p'");
        Flyway.configure().dataSource(source).load().migrate();
        assertThat(deploymentProbe(db,"canary","ios","stable","upgrade")).isFalse();
        assertThat(deploymentProbe(db,"canary","ios","stable","rollback-legacy")).isTrue();
        assertThat(deploymentProbe(db,"canary","ios","stable","rollback-release")).isFalse();
    }

    private boolean deploymentProbe(JdbcTemplate db,String owner,String platform,String channel) {
        return deploymentProbe(db,owner,platform,channel,"upgrade");
    }

    private boolean deploymentProbe(JdbcTemplate db,String owner,String platform,String channel,String mode) {
        return Boolean.TRUE.equals(db.execute((org.springframework.jdbc.core.ConnectionCallback<Boolean>) connection->{
            try(var bind=connection.prepareStatement("SET @probe_merchant=?,@probe_platform=?,@probe_channel=?,@probe_mode=?")) {
                bind.setString(1,owner);
                bind.setString(2,platform);
                bind.setString(3,channel);
                bind.setString(4,mode);
                bind.execute();
            }
            var sql=new org.springframework.core.io.FileSystemResource("../docker/health/check-version-data.sql");
            org.springframework.jdbc.datasource.init.ScriptUtils.executeSqlScript(connection,sql);
            try(var query=connection.createStatement();var result=query.executeQuery("SELECT @probe_ready")) {
                return result.next() && result.getBoolean(1);
            }
        }));
    }

    @Test void existingPackageAndHotJsonAndMerchantPrecedence() throws Exception {
        jdbc.update("""
                INSERT INTO tb_version_config(merchant_no,platform,channel,config_type,version,min_version,force_update,
                  download_url,manifest_url,file_md5,file_size,title,content,redirect_to_store,status)
                VALUES (?, 'ios','stable','package','2','1',1,'/package',NULL,'abc',0,'A','B',1,'published'),
                       (?, 'ios','stable','hot','3',NULL,0,NULL,'/hot',NULL,NULL,NULL,NULL,0,'published')
                """,merchant,merchant);
        mvc.perform(get(VERSION).header("X-Merchant-No",merchant).param("merchantNo","unknown")
                .param("platform","ios").param("channel","stable")).andExpect(status().isOk())
                .andExpect(content().json("""
                {"code":0,"message":"success","data":{"package":{"version":"2","minVersion":"1","force":true,"url":"/package",
                "md5":"abc","size":0,"title":"A","content":"B","redirectToStore":true},
                "hot":{"version":"3","force":false,"manifestUrl":"/hot","size":null,"title":null,"content":null}}}
                """,true));
        mvc.perform(get(VERSION).param("merchantNo",merchant).param("platform","ios").param("channel","empty"))
                .andExpect(content().json("{\"code\":0,\"message\":\"success\",\"data\":{\"package\":null,\"hot\":null}}",true));
        jdbc.update("UPDATE tb_version_merchant SET status=0 WHERE merchant_no=?",merchant);
        mvc.perform(get(VERSION).param("merchantNo",merchant).param("platform","ios").param("channel","disabled"))
                .andExpect(jsonPath("$.code").value(40401));
        mvc.perform(get(VERSION).param("platform","ios").param("channel","stable")).andExpect(jsonPath("$.code").value(40000));
        mvc.perform(get(VERSION).param("merchantNo",merchant).param("channel","stable")).andExpect(content().json(
                "{\"code\":500,\"msg\":\"系统异常，请稍后重试\"}",true));
    }
}
