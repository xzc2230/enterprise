package com.ruoyi.testsupport;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
public class MySqlRedisIntegrationTest {

    private static final int REDIS_PORT = 6379;

    protected static MySQLContainer<?> mysql() {
        return Containers.MYSQL;
    }

    protected static GenericContainer<?> redis() {
        return Containers.REDIS;
    }

    @DynamicPropertySource
    static void registerContainerProperties(DynamicPropertyRegistry registry) {
        MySQLContainer<?> mysql = mysql();
        GenericContainer<?> redis = redis();
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(REDIS_PORT));
    }

    @Test
    void startsApplicationAgainstContainers(
            @Autowired JdbcTemplate jdbc, @Autowired RedisConnectionFactory redisConnections) {
        assertThat(jdbc.queryForObject(
                "SELECT success FROM flyway_schema_history WHERE version = '1.0.0'", Boolean.class))
                .isTrue();
        assertThat(jdbc.queryForList("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = DATABASE()", String.class))
                .contains("tb_version_merchant", "tb_version_config");

        try (RedisConnection connection = redisConnections.getConnection()) {
            assertThat(connection.ping()).isEqualTo("PONG");
        }
    }

    // Spring can cache contexts across subclasses, so Ryuk cleans up at JVM exit.
    private static class Containers {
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
