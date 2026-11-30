package com.ruoyi.testsupport;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.Container;

import java.io.IOException;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class MySqlRedisIntegrationTest extends MySqlRedisTestSupport {

    @Test
    void startsApplicationAgainstContainers(
            @Autowired JdbcTemplate jdbc, @Autowired RedisConnectionFactory redisConnections)
            throws IOException, InterruptedException {
        assertThat(jdbc.queryForObject(
                "SELECT success FROM flyway_schema_history WHERE version = '1.0.0'", Boolean.class))
                .isTrue();
        assertThat(jdbc.queryForList("SELECT table_name FROM information_schema.tables "
                + "WHERE table_schema = DATABASE()", String.class))
                .contains("tb_version_merchant", "tb_version_config");

        String markerKey = "test:redis-container:" + UUID.randomUUID();
        String markerValue = UUID.randomUUID().toString();
        Container.ExecResult seed =
                redis().execInContainer("redis-cli", "SET", markerKey, markerValue, "EX", "300");
        assertThat(seed.getExitCode()).as("redis-cli stderr: %s", seed.getStderr()).isZero();
        assertThat(seed.getStdout().strip()).isEqualTo("OK");

        try (RedisConnection connection = redisConnections.getConnection()) {
            assertThat(connection.stringCommands().getDel(markerKey.getBytes(UTF_8)))
                    .as("marker written directly to the Redis container")
                    .isEqualTo(markerValue.getBytes(UTF_8));
        }
    }
}
