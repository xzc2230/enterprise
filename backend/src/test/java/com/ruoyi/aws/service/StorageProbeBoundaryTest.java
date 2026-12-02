package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.controller.AwsStorageConfigController;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.mapper.StorageProbeMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class StorageProbeBoundaryTest {
    @Test
    void deniedHeadBucketStopsVerificationBeforeAnyJournalOrS3Mutation() {
        var s3 = mock(S3Client.class);
        var journal = mock(StorageProbeMapper.class);
        var store = mock(ProbeJournalStore.class);
        var verifier = new StorageProbeVerifier(journal, store);
        var row = new AwsStorageConfig();
        row.setId(7L);
        row.setBucket("approved-bucket");
        var clients = mock(com.ruoyi.aws.storage.S3ClientFactory.class);
        when(clients.create(row)).thenReturn(s3);
        var checks = new StorageConnectionCheck(clients,verifier);
        var denied = S3Exception.builder().statusCode(403).build();
        when(s3.headBucket(any(HeadBucketRequest.class))).thenThrow(denied);
        assertThat(checks.verify(row,row,"candidate-proof","ROTATE",null,new StorageProbeVerifier.Deadline()).message())
                .isEqualTo("FORBIDDEN");
        verify(clients,never()).accountId(any(),any());
        verify(s3).headBucket(any(HeadBucketRequest.class));
        verify(s3, never()).putObject(any(PutObjectRequest.class), any(RequestBody.class));
        verifyNoInteractions(store, journal);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void cleanupReturnsApprovedTimeoutAndOwnershipConflictEnvelopes(boolean timeout) throws Exception {
        var configs = mock(AwsStorageConfigMapper.class);
        var checks = mock(StorageConnectionCheck.class);
        var row = new AwsStorageConfig();
        row.setId(7L);
        row.setLastTestResult("CLEANUP_PENDING");
        row.setProbeCleanup("{}");
        when(configs.selectVisible(7L, 42L, true)).thenReturn(row);
        var recovery = when(checks.recover(eq(row), isNull(), isNull(), any()));
        if (timeout) recovery.thenReturn(new StorageConnectionCheck.Outcome("CLEANUP_TIMEOUT", null));
        else recovery.thenThrow(StorageFailure.conflict());
        var service = new AwsStorageConfigService(configs, null, checks, null, null);
        var mvc = MockMvcBuilders.standaloneSetup(new AwsStorageConfigController(service)).build();
        var principal = new LoginUser(42L, "operator", Set.of());
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of()));
        var previous = SecurityContextHolder.getContext();
        SecurityContextHolder.setContext(context);
        try {
            mvc.perform(post("/api/aws/storage-configs/7/cleanup").requestAttr("requestId", "test-request"))
                    .andExpect(status().is(timeout ? 503 : 409))
                    .andExpect(jsonPath("$.code").value(timeout ? "DEPENDENCY_UNAVAILABLE" : "CONFLICT"))
                    .andExpect(jsonPath("$.message").value(timeout ? "Storage service unavailable"
                            : "Storage configuration change conflicts with its current state"))
                    .andExpect(jsonPath("$.requestId").value("test-request"));
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    @Test
    void testWithPendingProbeOnlyChecksConnectionAndPreservesCleanupState() throws Exception {
        var configs = mock(AwsStorageConfigMapper.class);
        var checks = mock(StorageConnectionCheck.class);
        var row = new AwsStorageConfig();
        row.setId(7L);
        row.setLastTestResult("CLEANUP_PENDING");
        row.setProbeCleanup("{}");
        when(configs.selectVisible(7L, 42L, true)).thenReturn(row);
        when(checks.test(eq(row), any())).thenReturn(new StorageConnectionCheck.Outcome("REACHABLE_READ_ONLY", "123456789012"));
        var service = new AwsStorageConfigService(configs, null, checks, null, null);
        var mvc = MockMvcBuilders.standaloneSetup(new AwsStorageConfigController(service)).build();
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                new LoginUser(42L, "operator", Set.of()), null, List.of()));
        var previous = SecurityContextHolder.getContext();
        SecurityContextHolder.setContext(context);
        try {
            mvc.perform(post("/api/aws/storage-configs/7/test"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.message").value("REACHABLE_READ_ONLY"));
            verify(checks, never()).recover(any(), any(), any(), any());
            verify(configs, never()).recordTest(any());
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    @Test
    void pendingProbeReadOnlyPreflightDoesNotAdvanceCheckpoint() {
        var journal = mock(StorageProbeMapper.class);
        var store = mock(ProbeJournalStore.class);
        var s3 = mock(S3Client.class);
        var row = new AwsStorageConfig();
        row.setId(7L);
        row.setBucket("approved-bucket");
        row.setProbeCleanup("{}");
        when(journal.roots(7L, 0)).thenReturn(List.of(new StorageProbeMapper.Root(11L, "project-a/", 0)));
        when(s3.listObjectVersions(any(ListObjectVersionsRequest.class)))
                .thenReturn(ListObjectVersionsResponse.builder().build());
        new StorageProbeVerifier(journal, store).preflight(s3, row, "123456789012", new StorageProbeVerifier.Deadline());
        verifyNoInteractions(store);
        verify(s3).listObjectVersions(any(ListObjectVersionsRequest.class));
    }
}
