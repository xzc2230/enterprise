package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.testsupport.MySqlRedisTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Transactional
class StorageConfigDeletionTest extends MySqlRedisTestSupport {
    @Autowired JdbcTemplate jdbc;
    @Autowired AwsStorageConfigService storage;
    @Autowired AwsProjectService projects;

    @AfterEach void clearSecurityContext() { SecurityContextHolder.clearContext(); }

    @Test void deletesTheBoundProjectGraphAndKeepsOtherProjectsAndMerchants() {
        long user = login();
        long config = config("delete-me", user);
        long retained = config("keep-me", user);
        long project = project("purge-merchant", "purge", config);
        long other = project("keep-merchant", "keep", retained);
        jdbc.update("INSERT INTO sys_user_project_scope(user_id,project_id) VALUES (?,?),(?,?)", user, project, user, other);
        long root = folder(project, null, "/", "/", 0);
        long child = folder(project, root, "child", "/child", 1);
        folder(other, null, "/", "/", 0);
        jdbc.update("""
                INSERT INTO tb_file_object(project_id,folder_id,storage_config_id,display_name,origin,external_url,status,created_by,updated_by)
                VALUES (?,?,?,'app.apk','EXTERNAL','https://example.test/app.apk','AVAILABLE','test','test')
                """, project, child, config);
        long file = id("SELECT id FROM tb_file_object WHERE project_id=?", project);
        jdbc.update("""
                INSERT INTO tb_version_release(release_no,project_id,merchant_no,platform,channel,release_type,version,status,created_by,updated_by)
                VALUES ('purge-test',?,'purge-merchant','android','stable','package','1.0.0','DRAFT','test','test')
                """, project);
        long release = id("SELECT id FROM tb_version_release WHERE project_id=?", project);
        jdbc.update("""
                INSERT INTO tb_version_release_file(release_id,file_id,file_role,project_id,sort_order,required_flag,created_by,updated_by)
                VALUES (?,?,'PACKAGE',?,0,TRUE,'test','test')
                """, release, file, project);
        jdbc.update("INSERT INTO tb_version_config_api_id(release_id) VALUES (?)", release);
        jdbc.update("""
                INSERT INTO tb_project_bill(project_id,period_type,period_start,period_end,currency,status,total_amount,frozen_at,created_by,updated_by)
                VALUES (?,'MONTH','2026-01-01','2026-02-01','USD','FROZEN',0,CURRENT_TIMESTAMP,'test','test')
                """, project);

        assertThat(projects.list("  ", 1, 20).items()).extracting(p -> p.id()).contains(project, other);
        assertThat(storage.deletionImpact(config)).isEqualTo(new StorageConfigDataPurge.Impact(1, 2, 1, 1, 1));
        storage.delete(config);

        for (String table : List.of("tb_file_folder", "tb_file_object", "tb_version_release", "tb_project_bill", "sys_user_project_scope")) {
            assertThat(id("SELECT COUNT(*) FROM " + table + " WHERE project_id=?", project)).isZero();
        }
        assertThat(id("SELECT COUNT(*) FROM tb_version_config_api_id WHERE release_id=?", release)).isZero();
        assertThat(id("SELECT COUNT(*) FROM tb_aws_storage_config WHERE id=?", config)).isZero();
        assertThat(id("SELECT COUNT(*) FROM tb_storage_project WHERE id=?", other)).isOne();
        assertThat(id("SELECT COUNT(*) FROM tb_version_merchant WHERE merchant_no='purge-merchant'")).isOne();
    }

    @Test void refusesDeletingAConfigWithAProjectOutsideTheOperatorsScope() {
        long user = login();
        long config = config("shared-target", user);
        long visible = project("scope-allowed", "allowed", config);
        long hidden = project("scope-hidden", "hidden", config);
        jdbc.update("INSERT INTO sys_user_project_scope(user_id,project_id) VALUES (?,?)", user, visible);

        assertThatThrownBy(() -> storage.delete(config)).isInstanceOf(StorageFailure.class);
        assertThat(id("SELECT COUNT(*) FROM tb_storage_project WHERE id IN (?,?)", visible, hidden)).isEqualTo(2);
    }

    private long login() {
        jdbc.update("INSERT INTO sys_user(user_name,password) VALUES ('purge-test-user','unused')");
        long user = id("SELECT user_id FROM sys_user WHERE user_name='purge-test-user'");
        var principal = new LoginUser(user, "purge-test-user", Set.of("aws:storage:remove"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        return user;
    }

    private long config(String name, long user) {
        jdbc.update("""
                INSERT INTO tb_aws_storage_config(name,region,bucket,access_key_ciphertext,secret_key_ciphertext,created_by,updated_by)
                VALUES (?,'us-east-1','purge-test-bucket','unused','unused',?,'test')
                """, name, "user:" + user);
        return id("SELECT id FROM tb_aws_storage_config WHERE name=?", name);
    }

    private long project(String merchant, String code, long config) {
        jdbc.update("INSERT INTO tb_version_merchant(merchant_no) VALUES (?)", merchant);
        jdbc.update("""
                INSERT INTO tb_storage_project(merchant_no,project_code,project_name,storage_config_id,root_prefix,currency,created_by,updated_by)
                VALUES (?,?,?,?,?,'USD','test','test')
                """, merchant, code, code, config, "merchant/" + merchant + "/project/" + code);
        return id("SELECT id FROM tb_storage_project WHERE merchant_no=? AND project_code=?", merchant, code);
    }

    private long folder(long project, Long parent, String name, String path, int depth) {
        jdbc.update("""
                INSERT INTO tb_file_folder(project_id,parent_id,folder_name,path_cache,depth,status,created_by,updated_by)
                VALUES (?,?,?,?,?,'ACTIVE','test','test')
                """, project, parent, name, path, depth);
        return id("SELECT id FROM tb_file_folder WHERE project_id=? AND path_cache=?", project, path);
    }

    private long id(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }
}
