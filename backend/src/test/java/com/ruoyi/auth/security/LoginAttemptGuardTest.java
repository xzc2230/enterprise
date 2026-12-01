package com.ruoyi.auth.security;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LoginAttemptGuardTest {
    @Test
    void rejectsBeforePasswordHashWhenEitherBoundIsExceeded() {
        var redis = mock(StringRedisTemplate.class);
        var request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("203.0.113.20");
        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenReturn(0L, 1L);
        var guard = new LoginAttemptGuard(redis, 30, 10, 60, 8, false);
        guard.before(request, "operator");
        assertThatThrownBy(() -> guard.before(request, "operator"))
                .isInstanceOf(LoginRateLimitException.class);
    }

    @Test
    void failedAttemptCreatesNonBlockingExponentialCooldownAndSuccessClearsIt() {
        var redis = mock(StringRedisTemplate.class);
        var request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("203.0.113.20");
        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString())).thenReturn(1L);
        when(redis.execute(any(DefaultRedisScript.class), anyList(), anyString(), anyString(), anyString()))
                .thenReturn(1L);
        var guard = new LoginAttemptGuard(redis, 30, 10, 60, 8, false);
        guard.failure(request, "operator");
        assertThatThrownBy(() -> guard.before(request, "operator"))
                .isInstanceOf(LoginRateLimitException.class);
        guard.success(request, "operator");
        verify(redis, atLeastOnce()).delete(argThat((String key) -> key.contains("failure")));
    }

    @Test
    void forwardedAddressIsUsedOnlyWhenThePrivateIngressContractEnablesIt() {
        var request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("172.20.0.8");
        when(request.getHeader("X-Forwarded-For")).thenReturn("198.51.100.7");
        assertThat(LoginAttemptGuard.clientAddress(request, false)).isEqualTo("172.20.0.8");
        assertThat(LoginAttemptGuard.clientAddress(request, true)).isEqualTo("198.51.100.7");
        when(request.getHeader("X-Forwarded-For")).thenReturn("198.51.100.7, 10.0.0.1");
        assertThat(LoginAttemptGuard.clientAddress(request, true)).isEqualTo("172.20.0.8");
    }
}
