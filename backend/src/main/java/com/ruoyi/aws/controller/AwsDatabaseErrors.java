package com.ruoyi.aws.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.auth.controller.AuthController;
import com.ruoyi.aws.service.StorageFailure;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@RestControllerAdvice(basePackageClasses = {AwsStorageConfigController.class, AuthController.class})
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AwsDatabaseErrors {
    private final ObjectMapper json;

    public AwsDatabaseErrors(ObjectMapper json) {
        this.json = json;
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public void unavailable(HttpServletRequest request, HttpServletResponse response) throws IOException {
        var error = StorageFailure.unavailable();
        response.setStatus(error.status().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        json.writeValue(response.getOutputStream(), new AwsStorageConfigController.ErrorBody(
                error.code(), error.getMessage(), (String) request.getAttribute("requestId")));
    }

    // Bearer authentication reloads the active user before control reaches an MVC exception handler.
    public OncePerRequestFilter authenticationBoundary() {
        return new OncePerRequestFilter() {
            private final AntPathRequestMatcher awsRoutes = new AntPathRequestMatcher("/api/aws/**");

            @Override
            protected boolean shouldNotFilter(HttpServletRequest request) {
                return !awsRoutes.matches(request);
            }

            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                    throws ServletException, IOException {
                try {
                    chain.doFilter(request, response);
                } catch (DataAccessException | TransactionException failure) {
                    if (response.isCommitted()) {
                        throw failure;
                    }
                    response.resetBuffer();
                    unavailable(request, response);
                }
            }
        };
    }
}
