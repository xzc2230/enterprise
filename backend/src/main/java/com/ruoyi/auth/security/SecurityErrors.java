package com.ruoyi.auth.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.io.IOException;
import java.util.UUID;

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SecurityErrors {
    private final ObjectMapper json;

    public SecurityErrors(ObjectMapper json) {
        this.json = json;
    }

    @ExceptionHandler(AuthenticationException.class)
    public void unauthorized(HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        write(response, 401, "UNAUTHENTICATED", "Authentication required");
    }

    @ExceptionHandler(AccessDeniedException.class)
    public void forbidden(HttpServletResponse response) throws IOException {
        write(response, 403, "FORBIDDEN", "Permission denied");
    }

    public void invalidLoginRequest(HttpServletResponse response) throws IOException {
        write(response, 400, "INVALID_ARGUMENT", "A username and password are required");
    }

    private void write(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        json.writeValue(response.getOutputStream(), new ErrorBody(code, message, UUID.randomUUID().toString()));
    }

    private record ErrorBody(String code, String message, String requestId) {}
}
