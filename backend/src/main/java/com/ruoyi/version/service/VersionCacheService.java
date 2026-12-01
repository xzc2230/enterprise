package com.ruoyi.version.service;

import com.ruoyi.common.core.redis.RedisCache;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.version.domain.vo.ClientVersionResponse;
import com.ruoyi.version.domain.vo.VersionCacheEntry;
import com.ruoyi.version.domain.vo.VersionReadSource;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;
import java.util.function.Function;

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
        return getRouted(merchantNo,platform,channel,
                () -> new VersionReadSource(currentSource.getAsLong(),0,0,"",!Boolean.TRUE.equals(merchantInvalidChecker.get())),loader);
    }

    public ClientVersionResponse getRouted(String merchant,String platform,String channel,Supplier<VersionReadSource> routing,
                                            LongFunction<ClientVersionResponse> loader) {
        return getEntry(merchant,platform,channel,routing,s -> VersionCacheEntry.ofData(loader.apply(s.projectId()),s)).getData();
    }

    public VersionCacheEntry getEntry(String merchant,String platform,String channel,Supplier<VersionReadSource> routing,
                                      Function<VersionReadSource,VersionCacheEntry> loader) {
        String tuple=segment(merchant)+":"+segment(platform)+":"+segment(channel);
        String base=keyPrefix()+"version:v2:cfg:"+tuple+":download-v1:";
        VersionReadSource source=routing.get();
        VersionCacheEntry cached=redisCache.getCacheObject(entryKey(base,source));
        if (cached!=null && cached.matches(source)) return data(cached);
        RLock lock=redissonClient.getLock(keyPrefix()+"version:v2:lock:cfg:"+tuple);
        try {
            boolean acquired=lock.tryLock(com.ruoyi.version.constant.VersionConstants.LOCK_WAIT_SECONDS,TimeUnit.SECONDS);
            return loadStable(base,routing,loader,acquired);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServiceException("系统繁忙，请稍后重试");
        } finally {
            if (lock.isHeldByCurrentThread()) lock.unlock();
        }
    }

    private VersionCacheEntry loadStable(String base,Supplier<VersionReadSource> routing,
                                         Function<VersionReadSource,VersionCacheEntry> loader,boolean ownsLock) {
        for (int attempt=0;attempt<2;attempt++) {
            VersionReadSource source=routing.get();
            String key=entryKey(base,source);
            VersionCacheEntry cached=redisCache.getCacheObject(key);
            if (cached!=null && cached.matches(source)) return data(cached);
            var entry=source.enabled()?loader.apply(source):VersionCacheEntry.ofData(null,source);
            // A concurrent disable, re-enable, fallback publish or binding change cannot seed the new generation.
            if (!source.equals(routing.get())) continue;
            if (ownsLock) {
                int ttl=source.enabled()?configTtlSeconds+jitter(configTtlJitterSeconds):nullTtlSeconds+jitter(Math.max(nullTtlSeconds/2,1));
                redisCache.setCacheObject(key,entry,ttl,TimeUnit.SECONDS);
            }
            return data(entry);
        }
        throw new ServiceException("系统繁忙，请稍后重试");
    }

    private static String entryKey(String base,VersionReadSource source) {
        return base+source.merchantId()+":"+source.generation()+":"+source.projectId()+":"+source.contentStamp()+":"+source.enabled();
    }

    private static VersionCacheEntry data(VersionCacheEntry entry) {
        if (entry.isNullValue()) throw new ServiceException("商户不可用",40401);
        return entry;
    }

    private static String segment(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    public void evictClientVersion(String merchant,String platform,String channel) {
        String tuple=segment(merchant)+":"+segment(platform)+":"+segment(channel);
        withLock(keyPrefix()+"version:v2:lock:cfg:"+tuple,
                ()->deletePattern(keyPrefix()+"version:v2:cfg:"+tuple+":*"));
        purgeRetiredConfigKeys();
    }

    private void withLock(String lockKey,Runnable action) {
        RLock lock=redissonClient.getLock(lockKey);
        try {
            if (!lock.tryLock(com.ruoyi.version.constant.VersionConstants.LOCK_WAIT_SECONDS,TimeUnit.SECONDS))
                throw new IllegalStateException("Version cache is busy");
            action.run();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Version cache invalidation interrupted",interrupted);
        } finally {
            if (lock.isHeldByCurrentThread()) lock.unlock();
        }
    }

    public void evictAllClientVersionsByMerchant(String merchant) {
        deletePattern(keyPrefix()+"version:v2:cfg:"+segment(merchant)+":*");
        purgeRetiredConfigKeys();
        deletePattern(keyPrefix()+"version:merchant:*");
    }

    private void deletePattern(String pattern) {
        for (String key:redissonClient.getKeys().getKeysByPattern(pattern)) redisCache.deleteObject(key);
    }

    private void purgeRetiredConfigKeys() {
        // The production Redis cutover revokes the entire old identity before admitting V2.
        // This scan only reclaims immutable leftovers, including all database-equivalent spellings.
        deletePattern(keyPrefix()+"version:cfg:*");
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
