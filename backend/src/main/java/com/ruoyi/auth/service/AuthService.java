package com.ruoyi.auth.service;

import com.ruoyi.auth.domain.SysUser;
import com.ruoyi.auth.mapper.SysUserMapper;
import com.ruoyi.auth.security.LoginUser;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class AuthService {
    private final SysUserMapper users;
    private final PasswordEncoder passwords;
    private final String dummyHash;

    public AuthService(SysUserMapper users, PasswordEncoder passwords) {
        this.users = users;
        this.passwords = passwords;
        this.dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    public LoginUser authenticate(String username, String password) {
        SysUser user = users.findActiveUser(username);
        if (password.getBytes(StandardCharsets.UTF_8).length > 72
                || !passwords.matches(password, user == null ? dummyHash : user.password()) || user == null) {
            throw new BadCredentialsException("Invalid credentials");
        }
        LoginUser principal = new LoginUser(user.userId(), user.userName(), users.permissions(user.userId()));
        // BCrypt runs without a connection. Recheck the ID, active status and hash after verification.
        if (!user.equals(users.findActiveUser(username))) {
            throw new BadCredentialsException("Invalid credentials");
        }
        return principal;
    }

    @Transactional(readOnly = true)
    public LoginUser loadActiveUser(long userId) {
        String username = users.findActiveUsername(userId);
        if (username == null) {
            throw new BadCredentialsException("Invalid account");
        }
        return new LoginUser(userId, username, users.permissions(userId));
    }

    @Transactional(readOnly = true)
    public Me me(LoginUser user) {
        return new Me(user.userId(), user.username(), user.permissions(),
                users.merchantNos(user.userId()), users.projectIds(user.userId()));
    }

    public record Me(long userId, String username, Set<String> permissions,
                     List<String> merchantNos, List<Long> projectIds) {}
}
