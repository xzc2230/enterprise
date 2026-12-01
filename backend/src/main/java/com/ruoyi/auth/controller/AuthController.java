package com.ruoyi.auth.controller;

import com.ruoyi.auth.security.JwtService;
import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.auth.security.LoginAttemptGuard;
import com.ruoyi.auth.security.SecurityErrors;
import com.ruoyi.auth.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;

@RestController
@RequestMapping("/api/aws/auth")
public class AuthController {
    private final AuthService users;
    private final JwtService tokens;
    private final SecurityErrors errors;
    private final LoginAttemptGuard attempts;

    public AuthController(AuthService users, JwtService tokens, SecurityErrors errors, LoginAttemptGuard attempts) {
        this.users = users;
        this.tokens = tokens;
        this.errors = errors;
        this.attempts = attempts;
    }

    @PostMapping("/login")
    public Data<LoginResult> login(@Valid @RequestBody LoginRequest request, HttpServletRequest servletRequest) {
        attempts.before(servletRequest, request.username());
        try {
            LoginUser user = users.authenticate(request.username(), request.password());
            attempts.success(servletRequest, request.username());
            return new Data<>(new LoginResult(tokens.issue(user), JwtService.LIFETIME.toSeconds()));
        } catch (AuthenticationException rejected) {
            attempts.failure(servletRequest, request.username());
            throw rejected;
        }
    }

    @GetMapping("/me")
    public Data<AuthService.Me> me(@AuthenticationPrincipal LoginUser user) {
        return new Data<>(users.me(user));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    public void invalidLogin(HttpServletRequest request, HttpServletResponse response) throws IOException {
        errors.invalidLoginRequest(request, response);
    }

    public record Data<T>(T data) {}
    public record LoginRequest(@NotBlank String username, @NotBlank String password) {
        @Override public String toString() { return "LoginRequest"; }
    }
    public record LoginResult(String accessToken, long expiresIn) {
        @Override public String toString() { return "LoginResult[expiresIn=" + expiresIn + "]"; }
    }
}
