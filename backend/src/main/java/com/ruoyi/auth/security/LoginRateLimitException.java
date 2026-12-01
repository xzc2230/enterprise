package com.ruoyi.auth.security;

import org.springframework.security.core.AuthenticationException;

public final class LoginRateLimitException extends AuthenticationException {
    private final long retryAfter;

    public LoginRateLimitException(long retryAfter) {
        super("Login temporarily rate limited");
        this.retryAfter = Math.max(1, retryAfter);
    }

    public long retryAfter() { return retryAfter; }
}
