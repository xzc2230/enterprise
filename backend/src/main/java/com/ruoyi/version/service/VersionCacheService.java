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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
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
        return getRouted(merchantNo,platform,channel,
                () -> new VersionReadSource(currentSource.getAsLong(),0,0,"",!Boolean.TRUE.equals(merchantInvalidChecker.get())),loader);
    }

    public ClientVersionResponse getRouted(String merchant,String platform,String channel,Supplier<VersionReadSource> routing,
                                            LongFunction<ClientVersionResponse> loader) {
        String tuple=segment(merchant)+":"+segment(platform)+":"+segment(channel);
        String base=keyPrefix()+"version:v2:cfg:"+tuple+":";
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

    private ClientVersionResponse loadStable(String base,Supplier<VersionReadSource> routing,
                                              LongFunction<ClientVersionResponse> loader,boolean ownsLock) {
        for (int attempt=0;attempt<2;attempt++) {
            VersionReadSource source=routing.get();
            String key=entryKey(base,source);
            VersionCacheEntry cached=redisCache.getCacheObject(key);
            if (cached!=null && cached.matches(source)) return data(cached);
            ClientVersionResponse response=source.enabled()?loader.apply(source.projectId()):null;
            // A concurrent disable, re-enable, fallback publish or binding change cannot seed the new generation.
            if (!source.equals(routing.get())) continue;
            var entry=VersionCacheEntry.ofData(response,source);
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

    private static ClientVersionResponse data(VersionCacheEntry entry) {
        if (entry.isNullValue()) throw new ServiceException("商户不可用",40401);
        return entry.getData();
    }

    private static String segment(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    public void evictClientVersion(String merchant,String platform,String channel) {
        String tuple=segment(merchant)+":"+segment(platform)+":"+segment(channel);
        withLock(keyPrefix()+"version:v2:lock:cfg:"+tuple,
                ()->deletePattern(keyPrefix()+"version:v2:cfg:"+tuple+":*"));
        String legacy=merchant+":"+platform+":"+channel;
        evictLegacy(legacyPattern(legacy),legacy::equalsIgnoreCase,Set.of(legacy));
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

    public void evictMerchant(String merchantNo) { redisCache.deleteObject(merchantKey(merchantNo)); }

    public void afterCommit(Runnable invalidate) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            invalidate.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { invalidate.run(); }
        });
    }

    public void evictAllClientVersionsByMerchant(String merchant) {
        deletePattern(keyPrefix()+"version:v2:cfg:"+segment(merchant)+":*");
        String raw=merchant+":";
        evictLegacy(legacyPattern(raw)+"*",suffix->suffix.regionMatches(true,0,raw,0,raw.length()),Set.of());
    }

    private void deletePattern(String pattern) {
        for (String key:redissonClient.getKeys().getKeysByPattern(pattern)) redisCache.deleteObject(key);
    }

    // Old nodes still use unencoded tuples. Discover both stored aliases and readers currently filling one.
    // The V2 prefix is disjoint even when a legacy merchant or channel itself contains a colon or wildcard.
    private void evictLegacy(String pattern,Predicate<String> matches,Set<String> exact) {
        String data=keyPrefix()+"version:cfg:";
        String lock=keyPrefix()+"version:lock:cfg:";
        Set<String> suffixes=new HashSet<>(exact);
        for (String prefix:List.of(data,lock)) {
            for(String key:redissonClient.getKeys().getKeysByPattern(prefix+pattern)) {
                String suffix=key.substring(prefix.length());
                if (matches.test(suffix)) suffixes.add(suffix);
            }
        }
        for(String suffix:suffixes) withLock(lock+suffix,()->redisCache.deleteObject(data+suffix));
    }

    private static String legacyPattern(String raw) {
        StringBuilder glob=new StringBuilder();
        raw.codePoints().forEach(c->{
            if ((c>='A' && c<='Z') || (c>='a' && c<='z'))
                glob.append('[').appendCodePoint(Character.toLowerCase(c)).appendCodePoint(Character.toUpperCase(c)).append(']');
            else if(c>127) glob.append('*');
            else {
                if ("*?[]\\".indexOf(c)>=0) glob.append((char)92);
                glob.appendCodePoint(c);
            }
        });
        return glob.toString();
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
