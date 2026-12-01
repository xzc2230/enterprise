package com.ruoyi.framework.config;

import org.redisson.spring.starter.RedissonAutoConfigurationCustomizer;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@Profile("prod")
public class ProductionRedisCredentials {
    // Redisson's explicit pool configuration and Spring Data use the same ACL identity.
    @Bean
    public RedissonAutoConfigurationCustomizer versionRedisCredentials(RedisProperties properties) {
        return config -> config.useSingleServer().setUsername(properties.getUsername()).setPassword(properties.getPassword());
    }
}
