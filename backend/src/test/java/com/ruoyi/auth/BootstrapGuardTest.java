package com.ruoyi.auth;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.FilterType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class BootstrapGuardTest {
    @TestConfiguration(proxyBeanMethods = false)
    @ComponentScan(basePackages = "com.ruoyi.auth", useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = ".*LocalAdminBootstrap"))
    static class BootstrapConfig {}

    private final ApplicationContextRunner contexts = new ApplicationContextRunner()
            .withUserConfiguration(BootstrapConfig.class)
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
            .withBean(PasswordEncoder.class, BCryptPasswordEncoder::new);

    @Test
    void defaultApplicationProfileDoesNotImplicitlyEnableBootstrap() {
        contexts.withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("app.auth.bootstrap-enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean("localAdminBootstrap"));
    }

    @Test
    void onlyExplicitFlagAndLocalProfileEnableBootstrap() {
        contexts.withPropertyValues("spring.profiles.active=local", "app.auth.bootstrap-enabled=true",
                        "app.auth.bootstrap-password=fixture-only")
                .run(context -> assertThat(context).hasBean("localAdminBootstrap"));
        contexts.withPropertyValues("spring.profiles.active=local")
                .run(context -> assertThat(context).doesNotHaveBean("localAdminBootstrap"));
        for (String profiles : new String[]{"prod", "test", "local,prod", "local,staging"}) {
            contexts.withPropertyValues("spring.profiles.active=" + profiles, "app.auth.bootstrap-enabled=true")
                    .run(context -> assertThat(context).doesNotHaveBean("localAdminBootstrap"));
        }
    }
}
