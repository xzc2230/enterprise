package com.ruoyi.aws.controller;

import com.ruoyi.auth.security.JwtService;
import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.auth.service.AuthService;
import com.ruoyi.aws.service.AwsStorageConfigService;
import com.ruoyi.testsupport.MySqlRedisTestSupport;
import com.ruoyi.version.service.IVersionConfigService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.CannotCreateTransactionException;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class AwsDependencyFailureTest extends MySqlRedisTestSupport {
    private static final String ROUTE = "/api/aws/storage-configs";
    private static final String DIAGNOSTIC = "private database diagnostic";
    private final LoginUser user = new LoginUser(42L, "operator", Set.of("aws:storage:list", "aws:storage:remove"));
    @Autowired MockMvc mvc;
    @Autowired JwtService tokens;
    @MockBean AuthService users;
    @MockBean AwsStorageConfigService storage;
    @MockBean IVersionConfigService versions;

    @Test
    void listHandlesDatabaseFailureWhileLoadingTheBearerPrincipal() throws Exception {
        when(users.loadActiveUser(user.userId())).thenThrow(new DataAccessResourceFailureException(DIAGNOSTIC));
        expectUnavailable(get(ROUTE));
        verifyNoInteractions(storage);
    }

    @Test
    void getHandlesFailureStartingThePrincipalLookupTransaction() throws Exception {
        when(users.loadActiveUser(user.userId())).thenThrow(new CannotCreateTransactionException(DIAGNOSTIC));
        expectUnavailable(get(ROUTE + "/7"));
        verifyNoInteractions(storage);
    }

    @Test
    void deleteHandlesFailureStartingTheControllerTransaction() throws Exception {
        when(users.loadActiveUser(user.userId())).thenReturn(user);
        doThrow(new CannotCreateTransactionException(DIAGNOSTIC)).when(storage).delete(7L);
        expectUnavailable(delete(ROUTE + "/7"));
        verify(storage).delete(7L);
    }

    @Test
    void legacyDatabaseFailureKeepsItsExistingEnvelope() throws Exception {
        when(versions.getClientVersion("m", "android", "stable"))
                .thenThrow(new CannotCreateTransactionException("legacy fixture"));
        mvc.perform(get("/api/v1/version").param("merchantNo", "m").param("platform", "android").param("channel", "stable"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(500))
                .andExpect(jsonPath("$.msg").exists()).andExpect(jsonPath("$.requestId").doesNotExist());
    }

    private void expectUnavailable(MockHttpServletRequestBuilder request) throws Exception {
        var result = mvc.perform(request.header("Authorization", "Bearer " + tokens.issue(user)))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("DEPENDENCY_UNAVAILABLE"))
                .andExpect(jsonPath("$.message").value("Storage service unavailable"))
                .andExpect(jsonPath("$.requestId").isNotEmpty()).andReturn();
        assertThat(result.getResponse().getContentAsString()).doesNotContain(DIAGNOSTIC);
    }
}
