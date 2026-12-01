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
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1.3.0__migrate_version_configs_to_releases.sql")).execute(source);
        assertThat(db.queryForList("SELECT status FROM tb_version_release ORDER BY version",String.class)).containsExactly("OFFLINE","DRAFT");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM tb_version_config",Long.class)).isEqualTo(2);
        assertThat(db.queryForList("SELECT external_url FROM tb_file_object WHERE origin='EXTERNAL' ORDER BY external_url",String.class))
                .containsExactly("/hot","/old");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM tb_version_release_file WHERE active",Long.class)).isEqualTo(2);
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
