package com.ruoyi.auth.security;

import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.security.Principal;
import java.util.Optional;
import java.util.Set;

public record LoginUser(Long userId, String username, Set<String> permissions) implements Principal {
    public LoginUser {
        permissions = Set.copyOf(permissions);
    }

    @Override
    public String getName() {
        return username;
    }

    public static Optional<LoginUser> current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof LoginUser user
                ? Optional.of(user) : Optional.empty();
    }

    public static LoginUser required() {
        return current().orElseThrow(() -> new AuthenticationCredentialsNotFoundException("Authentication required"));
    }
}
