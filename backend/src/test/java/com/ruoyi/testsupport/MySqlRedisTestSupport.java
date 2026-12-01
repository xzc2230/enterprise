package com.ruoyi.testsupport;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest
@ActiveProfiles("test")
public abstract class MySqlRedisTestSupport {

    private static final String JWT_SECRET = java.util.UUID.randomUUID().toString();
    private static final String STORAGE_KEY = java.util.Base64.getEncoder().encodeToString(
            new java.security.SecureRandom().generateSeed(32));
    private static final int REDIS_PORT = 6379;

    protected static MySQLContainer<?> mysql() {
        return Containers.MYSQL;
    }

    protected static GenericContainer<?> redis() {
        return Containers.REDIS;
    }

    @DynamicPropertySource
    protected static void registerContainerProperties(DynamicPropertyRegistry registry) {
        // Every cached context shares the same database, including tests that explicitly activate local.
        registry.add("aws.upload.recovery-delay-ms", () -> "3600000");
        registry.add("aws.release.cache-retry-ms", () -> "3600000");
        registry.add("aws.recycle.purge-delay-ms", () -> "3600000");
        registry.add("app.auth.jwt-secret", () -> JWT_SECRET);
        registry.add("aws.storage.master-key", () -> STORAGE_KEY);
        MySQLContainer<?> mysql = mysql();
        GenericContainer<?> redis = redis();
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(REDIS_PORT));
    }

    // Spring can cache contexts across subclasses, so Ryuk cleans up at JVM exit.
    private static final class Containers {
        private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
                .withDatabaseName("version_platform_test");
        private static final GenericContainer<?> REDIS =
                new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                        .withExposedPorts(REDIS_PORT);

        static {
            Startables.deepStart(MYSQL, REDIS).join();
        }
    }
}
