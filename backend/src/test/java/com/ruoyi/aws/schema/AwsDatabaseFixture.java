package com.ruoyi.aws.schema;

import com.ruoyi.testsupport.MySqlRedisTestSupport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

abstract class AwsDatabaseFixture extends MySqlRedisTestSupport {
    @Autowired JdbcTemplate jdbc;

    protected long createProject(String merchant) {
        jdbc.update("INSERT INTO tb_version_merchant (merchant_no) VALUES (?)", merchant);
        long config = createConfiguration();
        jdbc.update("""
                INSERT INTO tb_storage_project (merchant_no, project_code, project_name, storage_config_id,
                    root_prefix, currency, created_by, updated_by)
                VALUES (?, 'app', 'App', ?, 'root/', 'USD', 'user:1','user:1')
                """, merchant, config);
        return lastId();
    }

    protected long createConfiguration() {
        jdbc.update("""
                INSERT INTO tb_aws_storage_config (name, region, bucket, access_key_ciphertext, secret_key_ciphertext,
                    created_by, updated_by) VALUES ('cfg', 'us-west-1', 'test', 'fixture', 'fixture', 'user:1', 'user:1')
                """);
        return lastId();
    }

    protected long lastId() {
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}
