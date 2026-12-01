package com.ruoyi.auth.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.ServletRequestPathUtils;

import java.io.IOException;

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SecurityErrors {
    private static final Logger log = LoggerFactory.getLogger(SecurityErrors.class);
    private final ObjectMapper json;
    private final ObjectProvider<RequestMappingHandlerMapping> routes;

    public SecurityErrors(ObjectMapper json,
                          @Qualifier("requestMappingHandlerMapping") ObjectProvider<RequestMappingHandlerMapping> routes) {
        this.json = json;
        this.routes = routes;
    }

    @ExceptionHandler(AuthenticationException.class)
    public void unauthorized(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        write(request, response, 401, "UNAUTHENTICATED", "Authentication required");
    }

    @ExceptionHandler(AccessDeniedException.class)
    public void forbidden(HttpServletRequest request, HttpServletResponse response) throws IOException {
        write(request, response, 403, "FORBIDDEN", "Permission denied");
    }

    public void invalidLoginRequest(HttpServletRequest request, HttpServletResponse response) throws IOException {
        write(request, response, 400, "INVALID_ARGUMENT", "A username and password are required");
    }

    @ExceptionHandler(LoginRateLimitException.class)
    public void rateLimited(LoginRateLimitException limited, HttpServletRequest request,
                            HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(limited.retryAfter()));
        write(request, response, 429, "RATE_LIMITED", "Login temporarily unavailable");
    }

    private void write(HttpServletRequest request, HttpServletResponse response, int status, String code, String message)
            throws IOException {
        String id = (String) request.getAttribute(RequestCorrelationFilter.REQUEST_ID);
        String method = switch (request.getMethod()) {
            case "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "TRACE" -> request.getMethod();
            default -> "OTHER";
        };
        log.warn("Security rejection requestId={} method={} route={} status={} code={}",
                id, method, routeTemplate(request), status, code);
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        json.writeValue(response.getOutputStream(), new ErrorBody(code, message, id));
    }

    private String routeTemplate(HttpServletRequest request) {
        Object template = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (template == null) {
            // Entry points run before MVC dispatch. Resolve the application template without invoking its handler.
            try {
                if (!ServletRequestPathUtils.hasParsedRequestPath(request)) {
                    ServletRequestPathUtils.parseAndCache(request);
                }
                routes.getObject().getHandler(request);
                template = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            } catch (Exception unmatchedRoute) {
                return "unmapped";
            }
        }
        return template == null ? "unmapped" : template.toString();
    }

    private record ErrorBody(String code, String message, String requestId) {}
}
