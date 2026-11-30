package com.ruoyi.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.testsupport.MySqlRedisTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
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
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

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

    @Test
    void publicVersionAndDownloadReachTheirHandlers() throws Exception {
        mvc.perform(get("/api/v1/version").param("platform", "ios").param("channel", "stable"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(40000));
        mvc.perform(get("/api/aws/files/7/download").param("token", "opaque"))
                .andExpect(status().isOk()).andExpect(content().string("download-handler"));
    }
}
