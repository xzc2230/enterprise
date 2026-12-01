package com.ruoyi.auth.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

@Component
@Conditional(LocalAdminBootstrap.OnlyLocal.class)
@ConditionalOnProperty(name = "app.auth.bootstrap-enabled", havingValue = "true")
public class LocalAdminBootstrap implements ApplicationRunner {
    static class OnlyLocal implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return Arrays.equals(context.getEnvironment().getActiveProfiles(), new String[]{"local"});
        }
    }

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwords;
    private final String password;

    public LocalAdminBootstrap(JdbcTemplate jdbc, PasswordEncoder passwords,
                               @Value("${app.auth.bootstrap-password:}") String password) {
        this.jdbc = jdbc;
        this.passwords = passwords;
        this.password = password;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (password.isBlank() || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("Configure a nonblank bootstrap password of at most 72 UTF-8 bytes");
        }
        boolean created = false;
        try {
            jdbc.update("INSERT INTO sys_user(user_name, password) VALUES ('admin', ?)", passwords.encode(password));
            created = true;
        } catch (DuplicateKeyException alreadyProvisioned) {
            // Keep the existing password and role when a local volume is reused.
        }
        if (created) {
            jdbc.update("INSERT INTO sys_role(role_key, role_name) VALUES ('local_bootstrap_admin', 'Local admin')");
            jdbc.update("""
                INSERT INTO sys_user_role(user_id, role_id)
                SELECT u.user_id, r.role_id FROM sys_user u CROSS JOIN sys_role r
                WHERE u.user_name = 'admin' AND r.role_key = 'local_bootstrap_admin'
                """);
            jdbc.update("""
                INSERT INTO sys_role_permission(role_id, permission)
                SELECT role_id, '*:*:*' FROM sys_role WHERE role_key = 'local_bootstrap_admin'
                """);
        }
        jdbc.update("""
                INSERT IGNORE INTO tb_version_merchant(merchant_no, version_api_path, status, remark, create_by, update_by)
                VALUES ('local-demo', '/api/v1/version', 1, 'Local development', 'bootstrap', 'bootstrap')
                """);
        jdbc.update("""
                INSERT IGNORE INTO sys_user_merchant_scope(user_id, merchant_no)
                SELECT user_id, 'local-demo' FROM sys_user WHERE user_name = 'admin'
                """);
    }
}
