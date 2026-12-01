package com.ruoyi.version.service;

import com.ruoyi.common.core.redis.RedisCache;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.version.domain.vo.ClientVersionResponse;
import com.ruoyi.version.domain.vo.VersionCacheEntry;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;

@Component
public class VersionCacheService {

    private final RedisCache redisCache;
    private final RedissonClient redissonClient;
    private final Environment environment;

    @Value("${version.cache.ttl-seconds:300}")
    private int configTtlSeconds;

    @Value("${version.cache.ttl-jitter-seconds:60}")
    private int configTtlJitterSeconds;

    @Value("${version.cache.null-ttl-seconds:60}")
    private int nullTtlSeconds;

    public VersionCacheService(RedisCache redisCache, RedissonClient redissonClient, Environment environment) {
        this.redisCache = redisCache;
        this.redissonClient = redissonClient;
        this.environment = environment;
    }

    public ClientVersionResponse getOrLoad(String merchantNo, String platform, String channel,
                                           Supplier<ClientVersionResponse> loader,
                                           Supplier<Boolean> merchantInvalidChecker) {
        return getOrLoad(merchantNo,platform,channel,()->0L,ignored->loader.get(),merchantInvalidChecker);
    }

    public ClientVersionResponse getOrLoad(String merchantNo,String platform,String channel,LongSupplier currentSource,
                                           LongFunction<ClientVersionResponse> loader,Supplier<Boolean> merchantInvalidChecker) {
        String cacheKey = configKey(merchantNo, platform, channel);
        VersionCacheEntry cached = redisCache.getCacheObject(cacheKey);
        rejectInvalidMerchant(cached);
        long source=currentSource.getAsLong();
        if (matches(cached,source)) return cached.getData();

        String lockKey = configLockKey(merchantNo, platform, channel);
        RLock lock = redissonClient.getLock(lockKey);
        try {
            if (lock.tryLock(com.ruoyi.version.constant.VersionConstants.LOCK_WAIT_SECONDS, TimeUnit.SECONDS)) {
                cached = redisCache.getCacheObject(cacheKey);
                rejectInvalidMerchant(cached);
                if (matches(cached,source)) return cached.getData();

                if (Boolean.TRUE.equals(merchantInvalidChecker.get())) {
                    redisCache.setCacheObject(cacheKey, VersionCacheEntry.nullMarker(),
                            nullTtlSeconds + jitter(Math.max(nullTtlSeconds / 2, 1)), TimeUnit.SECONDS);
                    throw new ServiceException("商户不可用", 40401);
                }

                ClientVersionResponse data = loader.apply(source);
                redisCache.setCacheObject(cacheKey, VersionCacheEntry.ofData(data,source),
                        configTtlSeconds + jitter(configTtlJitterSeconds), TimeUnit.SECONDS);
                return data;
            }
            cached = redisCache.getCacheObject(cacheKey);
            rejectInvalidMerchant(cached);
            if (matches(cached,source)) return cached.getData();
            if (Boolean.TRUE.equals(merchantInvalidChecker.get())) {
                throw new ServiceException("商户不可用", 40401);
            }
            return loader.apply(source);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServiceException("系统繁忙，请稍后重试");
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private static boolean matches(VersionCacheEntry entry,long source) {
        return entry!=null && Long.valueOf(source).equals(entry.getSourceProject());
    }

    private static void rejectInvalidMerchant(VersionCacheEntry entry) {
        if (entry!=null && entry.isNullValue()) throw new ServiceException("商户不可用",40401);
    }

    public void evictClientVersion(String merchantNo, String platform, String channel) {
        // A cache miss can have read the previous publication before our transaction
        // committed. Serialize the deletion with that reader's final Redis write.
        RLock lock = redissonClient.getLock(configLockKey(merchantNo, platform, channel));
        try {
            if (!lock.tryLock(com.ruoyi.version.constant.VersionConstants.LOCK_WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Version cache is busy");
            }
            redisCache.deleteObject(configKey(merchantNo, platform, channel));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Version cache invalidation interrupted", interrupted);
        } finally {
            if (lock.isHeldByCurrentThread()) lock.unlock();
        }
    }

    public void evictMerchant(String merchantNo) {
        redisCache.deleteObject(merchantKey(merchantNo));
    }

    /** 管理端变更商户/版本后，清除该商户全部客户端版本缓存 */
    public void evictAllClientVersionsByMerchant(String merchantNo) {
        String pattern = keyPrefix() + "version:cfg:" + merchantNo + ":*";
        Iterable<String> keys = redissonClient.getKeys().getKeysByPattern(pattern);
        for (String key : keys) {
            redisCache.deleteObject(key);
        }
    }

    private String configKey(String merchantNo, String platform, String channel) {
        return keyPrefix() + "version:cfg:" + merchantNo + ":" + platform + ":" + channel;
    }

    private String configLockKey(String merchantNo, String platform, String channel) {
        return keyPrefix() + "version:lock:cfg:" + merchantNo + ":" + platform + ":" + channel;
    }

    private String merchantKey(String merchantNo) {
        return keyPrefix() + "version:merchant:" + merchantNo;
    }

    private String keyPrefix() {
        String env = environment.getProperty("spring.profiles.active", "dev");
        return "app:" + env + ":";
    }

    private int jitter(int maxJitter) {
        if (maxJitter <= 0) {
            return 0;
        }
        return ThreadLocalRandom.current().nextInt(maxJitter + 1);
    }
}
