package com.ruoyi.version.service;

import com.ruoyi.common.core.redis.RedisCache;
import com.ruoyi.version.constant.VersionConstants;
import com.ruoyi.version.domain.vo.ClientVersionResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

@Component
public class VersionCacheService {

    private final RedisCache redisCache;

    @Value("${version.cache.ttl-seconds:300}")
    private int configTtlSeconds;

    @Value("${version.merchant.cache.ttl-seconds:600}")
    private int merchantTtlSeconds;

    public VersionCacheService(RedisCache redisCache) {
        this.redisCache = redisCache;
    }

    public String configKey(String merchantNo, String platform, String channel) {
        return VersionConstants.CACHE_CONFIG_PREFIX + merchantNo + ":" + platform + ":" + channel;
    }

    public String merchantKey(String merchantNo) {
        return VersionConstants.CACHE_MERCHANT_PREFIX + merchantNo;
    }

    public ClientVersionResponse getClientVersion(String merchantNo, String platform, String channel) {
        return redisCache.getCacheObject(configKey(merchantNo, platform, channel));
    }

    public void setClientVersion(String merchantNo, String platform, String channel, ClientVersionResponse data) {
        redisCache.setCacheObject(configKey(merchantNo, platform, channel), data, configTtlSeconds, TimeUnit.SECONDS);
    }

    public void evictClientVersion(String merchantNo, String platform, String channel) {
        redisCache.deleteObject(configKey(merchantNo, platform, channel));
    }

    public void evictMerchant(String merchantNo) {
        redisCache.deleteObject(merchantKey(merchantNo));
    }
}
