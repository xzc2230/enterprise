package com.ruoyi.auth.security;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

@Component
public final class LoginAttemptGuard {
    private static final Logger AUDIT = LoggerFactory.getLogger(LoginAttemptGuard.class);
    private static final DefaultRedisScript<Long> BEFORE = new DefaultRedisScript<>("""
            local cooldown=redis.call('TTL',KEYS[3]); if cooldown>0 then return cooldown end
            local ip=redis.call('INCR',KEYS[1]); if ip==1 then redis.call('EXPIRE',KEYS[1],ARGV[3]) end
            local user=redis.call('INCR',KEYS[2]); if user==1 then redis.call('EXPIRE',KEYS[2],ARGV[3]) end
            if ip>tonumber(ARGV[1]) or user>tonumber(ARGV[2]) then return redis.call('TTL',ip>tonumber(ARGV[1]) and KEYS[1] or KEYS[2]) end
            return 0
            """, Long.class);
    private static final DefaultRedisScript<Long> FAILURE = new DefaultRedisScript<>("""
            local failures=redis.call('INCR',KEYS[1]); if failures==1 then redis.call('EXPIRE',KEYS[1],3600) end
            local cooldown=math.min(2^(failures-1),tonumber(ARGV[1])); redis.call('SET',KEYS[2],'1','EX',cooldown)
            return cooldown
            """, Long.class);

    private final StringRedisTemplate redis;
    private final int ipLimit;
    private final int userLimit;
    private final int windowSeconds;
    private final int maxBackoffSeconds;
    private final boolean trustForwardedFor;

    public LoginAttemptGuard(StringRedisTemplate redis,
            @Value("${app.auth.login.ip-limit:30}") int ipLimit,
            @Value("${app.auth.login.user-limit:10}") int userLimit,
            @Value("${app.auth.login.window-seconds:60}") int windowSeconds,
            @Value("${app.auth.login.max-backoff-seconds:32}") int maxBackoffSeconds,
            @Value("${app.auth.login.trust-forwarded-for:false}") boolean trustForwardedFor) {
        if (ipLimit < 1 || userLimit < 1 || windowSeconds < 1 || maxBackoffSeconds < 1) {
            throw new IllegalArgumentException("Login rate limits must be positive");
        }
        this.redis = redis;
        this.ipLimit = ipLimit;
        this.userLimit = userLimit;
        this.windowSeconds = windowSeconds;
        this.maxBackoffSeconds = maxBackoffSeconds;
        this.trustForwardedFor = trustForwardedFor;
    }

    public void before(HttpServletRequest request, String username) {
        Keys keys = keys(request, username, trustForwardedFor);
        Long retry = redis.execute(BEFORE, List.of(keys.ipWindow, keys.userWindow, keys.cooldown),
                Integer.toString(ipLimit), Integer.toString(userLimit), Integer.toString(windowSeconds));
        if (retry != null && retry > 0) {
            AUDIT.warn("Login limited requestId={} ipKey={} userKey={} retryAfter={}",
                    MDC.get("requestId"), keys.ipHash, keys.userHash, retry);
            throw new LoginRateLimitException(retry);
        }
    }

    public void failure(HttpServletRequest request, String username) {
        Keys keys = keys(request, username, trustForwardedFor);
        Long cooldown = redis.execute(FAILURE, List.of(keys.failureCount, keys.cooldown),
                Integer.toString(maxBackoffSeconds));
        AUDIT.warn("Login failed requestId={} ipKey={} userKey={} cooldown={}",
                MDC.get("requestId"), keys.ipHash, keys.userHash, cooldown);
    }

    public void success(HttpServletRequest request, String username) {
        Keys keys = keys(request, username, trustForwardedFor);
        redis.delete(keys.failureCount);
        redis.delete(keys.cooldown);
        AUDIT.info("Login succeeded requestId={} ipKey={} userKey={}",
                MDC.get("requestId"), keys.ipHash, keys.userHash);
    }

    private static Keys keys(HttpServletRequest request, String username, boolean trustForwardedFor) {
        String ip = digest(clientAddress(request, trustForwardedFor));
        String user = digest(username == null ? "" : username.strip().toLowerCase(Locale.ROOT));
        String prefix = "auth:login:";
        return new Keys(ip, user, prefix + "ip:" + ip, prefix + "user:" + user,
                prefix + "failure-count:" + ip + ":" + user, prefix + "failure-cooldown:" + ip + ":" + user);
    }

    static String clientAddress(HttpServletRequest request, boolean trustForwardedFor) {
        String remote = request.getRemoteAddr() == null ? "unknown" : request.getRemoteAddr();
        if (!trustForwardedFor) return remote;
        String forwarded = request.getHeader("X-Forwarded-For");
        return forwarded != null && forwarded.length() <= 45 && forwarded.matches("[0-9A-Fa-f:.]+")
                ? forwarded : remote;
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)), 0, 12);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Keys(String ipHash, String userHash, String ipWindow, String userWindow,
                        String failureCount, String cooldown) {}
}
