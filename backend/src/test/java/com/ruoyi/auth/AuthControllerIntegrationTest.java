package com.ruoyi.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.auth.security.LoginAttemptGuard;
import com.ruoyi.auth.security.LoginRateLimitException;
import com.ruoyi.testsupport.MySqlRedisTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ActiveProfiles(value = "local", inheritProfiles = false)
@AutoConfigureMockMvc(printOnlyOnFailure = false, print = org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint.NONE)
@Import(AuthControllerIntegrationTest.Probes.class)
class AuthControllerIntegrationTest extends MySqlRedisTestSupport {
    private static final String PASSWORD = UUID.randomUUID().toString();

    @DynamicPropertySource
    static void bootstrap(DynamicPropertyRegistry registry) {
        registry.add("app.auth.bootstrap-enabled", () -> "true");
        registry.add("app.auth.bootstrap-password", () -> PASSWORD);
        registry.add("app.auth.login.ip-limit", () -> "1000");
        registry.add("app.auth.login.user-limit", () -> "1000");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactions;
    @SpyBean PasswordEncoder passwords;
    @SpyBean LoginAttemptGuard loginAttempts;
    @Value("${app.auth.jwt-secret}") String signingSecret;

    @RestController
    static class Probes extends BaseController {
        @GetMapping("/api/aws/test/permission")
        @PreAuthorize("@ss.hasPermi('aws:project:list')")
        public String permission() { return getUsername(); }

        @GetMapping("/api/aws/files/7/download")
        public String download() { return "download-handler"; }
    }

    private ResultActions login(String password) throws Exception {
        return login("admin", password);
    }

    private ResultActions login(String username, String password) throws Exception {
        return mvc.perform(post("/api/aws/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(Map.of("username", username, "password", password))));
    }

    private String token(String username) throws Exception {
        String body = login(username, PASSWORD).andExpect(status().isOk()).andExpect(jsonPath("$.data.expiresIn").value(1800))
                .andReturn().getResponse().getContentAsString();
        JsonNode accessToken = json.readTree(body).at("/data/accessToken");
        assertThat(accessToken.asText()).isNotBlank();
        return accessToken.asText();
    }

    private String createAccount() {
        String username = "operator-" + UUID.randomUUID();
        jdbc.update("INSERT INTO sys_user(user_name, password) SELECT ?, password FROM sys_user WHERE user_name='admin'",
                username);
        return username;
    }

    private void expectUnauthorized(ResultActions result) throws Exception {
        result.andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").isNotEmpty()).andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    void awsEndpointRejectsAnonymousUser() throws Exception {
        expectUnauthorized(mvc.perform(get("/api/aws/projects")));
    }

    @Test
    void bootstrapAdminGetsThirtyMinuteTokenAndNoImplicitDataScope() throws Exception {
        String token = token("admin");
        JsonNode claims = json.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
        Long userId = jdbc.queryForObject("SELECT user_id FROM sys_user WHERE user_name='admin'", Long.class);
        assertThat(claims.path("sub").asText()).isEqualTo("user:" + userId);
        assertThat(claims.path("exp").asLong() - claims.path("iat").asLong()).isEqualTo(1800);
        mvc.perform(get("/api/aws/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.permissions[0]").value("*:*:*"))
                .andExpect(jsonPath("$.data.merchantNos").isEmpty()).andExpect(jsonPath("$.data.projectIds").isEmpty());
    }

    @Test
    void loginExposesCurrentIdentityAndExplicitScopes() throws Exception {
        String username = createAccount();
        String token = token(username);
        Long user = jdbc.queryForObject("SELECT user_id FROM sys_user WHERE user_name=?", Long.class, username);
        jdbc.update("INSERT INTO sys_user_merchant_scope(user_id,merchant_no) VALUES (?,?)", user, "test-merchant");
        jdbc.update("INSERT INTO sys_user_project_scope(user_id,project_id) VALUES (?,?)", user, 73);
        mvc.perform(get("/api/aws/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.username").value(username))
                .andExpect(jsonPath("$.data.userId").value(user)).andExpect(jsonPath("$.data.permissions").isArray())
                .andExpect(jsonPath("$.data.merchantNos[0]").value("test-merchant"))
                .andExpect(jsonPath("$.data.projectIds[0]").value(73))
                .andExpect(jsonPath("$.data.password").doesNotExist());
    }

    @Test
    void missingLoginFieldsUseContractValidationError() throws Exception {
        mvc.perform(post("/api/aws/auth/login").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"));
    }

    @Test
    void rejectsWrongPassword() throws Exception {
        expectUnauthorized(login("incorrect"));
    }

    @Test
    void boundedLoginReturnsRetryAfterWithoutRunningPasswordHash() throws Exception {
        doThrow(new LoginRateLimitException(7)).when(loginAttempts).before(any(), anyString());
        login(PASSWORD).andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "7"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        org.mockito.Mockito.verify(passwords, org.mockito.Mockito.never()).matches(anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void passwordComparisonReleasesDatabaseConnectionForKnownAndUnknownAccount(boolean known) throws Exception {
        var comparedWithoutConnection = new AtomicBoolean(false);
        doAnswer(call -> {
            comparedWithoutConnection.set(!TransactionSynchronizationManager.isActualTransactionActive()
                    && !TransactionSynchronizationManager.hasResource(dataSource));
            return call.callRealMethod();
        }).when(passwords).matches(anyString(), anyString());
        expectUnauthorized(login(known ? "admin" : "unknown-account", "incorrect"));
        assertThat(comparedWithoutConnection).isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void accountChangedDuringPasswordComparisonCannotObtainToken(boolean disable) throws Exception {
        String username = createAccount();
        var separateWrite = new TransactionTemplate(transactions);
        separateWrite.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        doAnswer(call -> {
            boolean matched = (boolean) call.callRealMethod();
            separateWrite.executeWithoutResult(ignored -> {
                if (disable) {
                    jdbc.update("UPDATE sys_user SET status='1' WHERE user_name=?", username);
                } else {
                    jdbc.update("UPDATE sys_user SET password=? WHERE user_name=?",
                            passwords.encode(UUID.randomUUID().toString()), username);
                }
            });
            return matched;
        }).when(passwords).matches(anyString(), anyString());
        expectUnauthorized(login(username, PASSWORD));
    }

    @Test
    void disabledAccountCannotLoginOrReuseAnIssuedToken() throws Exception {
        String username = createAccount();
        String token = token(username);
        jdbc.update("UPDATE sys_user SET status='1' WHERE user_name=?", username);
        expectUnauthorized(login(username, PASSWORD));
        expectUnauthorized(mvc.perform(get("/api/aws/auth/me").header("Authorization", "Bearer " + token)));
    }

    @Test
    void roleRevocationImmediatelyRemovesPermission() throws Exception {
        String username = createAccount();
        jdbc.update("INSERT INTO sys_role(role_key, role_name) VALUES (?, 'Project reader')", username);
        jdbc.update("INSERT INTO sys_role_permission SELECT role_id, 'aws:project:list' FROM sys_role WHERE role_key=?", username);
        jdbc.update("""
                INSERT INTO sys_user_role SELECT u.user_id, r.role_id FROM sys_user u CROSS JOIN sys_role r
                WHERE u.user_name=? AND r.role_key=?
                """, username, username);
        String token = token(username);
        mvc.perform(get("/api/aws/test/permission").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(content().string(username));
        jdbc.update("DELETE FROM sys_user_role WHERE user_id=(SELECT user_id FROM sys_user WHERE user_name=?)", username);
        mvc.perform(get("/api/aws/test/permission").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").isNotEmpty()).andExpect(jsonPath("$.requestId").isNotEmpty());
    }

    @Test
    void rejectsMalformedBearer() throws Exception {
        expectUnauthorized(mvc.perform(get("/api/aws/auth/me").header("Authorization", "Bearer invalid")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"different-signing-key", "expired", "different-issuer"})
    void rejectsInvalidSignedToken(String problem) throws Exception {
        Long id = jdbc.queryForObject("SELECT user_id FROM sys_user WHERE user_name='admin'", Long.class);
        Instant now = Instant.now();
        var claims = new JWTClaimsSet.Builder().subject("user:" + id)
                .issuer(problem.equals("different-issuer") ? "different-issuer" : "ruoyi-aws-file-center")
                .issueTime(Date.from(now.minusSeconds(120)))
                .expirationTime(Date.from(problem.equals("expired") ? now.minusSeconds(60) : now.plusSeconds(60)))
                .build();
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        String key = problem.equals("different-signing-key") ? UUID.randomUUID().toString() : signingSecret;
        jwt.sign(new MACSigner(key.getBytes(StandardCharsets.UTF_8)));
        expectUnauthorized(mvc.perform(get("/api/aws/auth/me").header("Authorization", "Bearer " + jwt.serialize())));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void rejectedLoginCorrelatesResponseAndSanitizedLog(CapturedOutput output) throws Exception {
        String marker = "omit-" + UUID.randomUUID();
        var result = mvc.perform(post("/api/aws/auth/login").queryParam("token", marker)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("username", marker, "password", marker))))
                .andExpect(status().isUnauthorized()).andReturn();
        String id = json.readTree(result.getResponse().getContentAsString()).path("requestId").asText();
        assertThat(id).isNotBlank();
        assertThat(result.getRequest().getAttribute("requestId")).isEqualTo(id);
        assertThat(output.getAll().lines().anyMatch(line -> line.contains(id) && line.contains("/api/aws/auth/login")
                && line.contains("POST") && line.contains("401") && line.contains("UNAUTHENTICATED"))).isTrue();
        assertThat(output.getAll().contains(marker)).isFalse();
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void entryPointLogsOnlyRegisteredRouteAndServerRequestId(CapturedOutput output) throws Exception {
        String marker = "omit-" + UUID.randomUUID();
        var result = mvc.perform(get("/api/aws/auth/me").queryParam("token", marker)
                        .header("X-Request-Id", marker).header("Authorization", "Bearer " + marker))
                .andExpect(status().isUnauthorized()).andReturn();
        String id = json.readTree(result.getResponse().getContentAsString()).path("requestId").asText();
        assertThat(id).isNotBlank().isNotEqualTo(marker);
        assertThat(result.getRequest().getAttribute("requestId")).isEqualTo(id);
        assertThat(output.getAll().lines().anyMatch(line -> line.contains(id) && line.contains("/api/aws/auth/me")
                && line.contains("GET") && line.contains("401") && line.contains("UNAUTHENTICATED"))).isTrue();
        assertThat(output.getAll().contains(marker)).isFalse();
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void publicVersionAndDownloadReachTheirHandlers() throws Exception {
        mvc.perform(get("/api/v1/version").param("platform", "ios").param("channel", "stable"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(40000));
        mvc.perform(get("/api/aws/files/7/download").param("token", "opaque"))
                .andExpect(status().isOk()).andExpect(content().string("download-handler"));
        expectUnauthorized(mvc.perform(post("/api/aws/files/7/download")));
        expectUnauthorized(mvc.perform(head("/api/aws/files/7/download")));
    }

    @Test
    void publicVersionServesPublishedPackage() throws Exception {
        String merchant = UUID.randomUUID().toString().replace("-", "");
        jdbc.update("INSERT INTO tb_version_merchant(merchant_no) VALUES (?)", merchant);
        jdbc.update("""
                INSERT INTO tb_version_config(merchant_no, platform, channel, config_type, version, download_url, status)
                VALUES (?, 'ios', 'stable', 'package', '3.1', '/client/package', 'published')
                """, merchant);
        mvc.perform(get("/api/v1/version").header("X-Merchant-No", merchant).param("platform", "ios").param("channel", "stable"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("success"))
                .andExpect(jsonPath("$.data.package.version").value("3.1"))
                .andExpect(jsonPath("$.data.package.url").value("/client/package"));
    }
}
