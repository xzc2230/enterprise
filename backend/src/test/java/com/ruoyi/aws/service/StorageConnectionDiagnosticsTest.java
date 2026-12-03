package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.storage.S3ClientFactory;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorageConnectionDiagnosticsTest {
    final S3ClientFactory clients=mock(S3ClientFactory.class);
    final S3Client s3=mock(S3Client.class);
    final StorageProbeVerifier probes=mock(StorageProbeVerifier.class);
    final StorageConnectionCheck checks=new StorageConnectionCheck(clients,probes);
    final AwsStorageConfig row=new AwsStorageConfig();
    StorageConnectionDiagnosticsTest(){row.setBucket("test-bucket");when(clients.create(any())).thenReturn(s3);when(clients.accountId(any(),any())).thenReturn("123456789012");}
    @Test void attributesBucketDenialWithoutLeakingAwsExceptionMessages(){
        when(s3.headBucket(any(HeadBucketRequest.class))).thenThrow(S3Exception.builder().statusCode(403).requestId("aws-request-1").message("secret-in-provider-message").build());
        var result=new ObjectMapper().valueToTree(checks.test(row,new StorageProbeVerifier.Deadline()));
        assertThat(result.at("/steps/0/requiredActions/0").asText()).isEqualTo("s3:ListBucket");
        assertThat(result.at("/steps/0/status").asText()).isEqualTo("FAILED");
        assertThat(result.at("/steps/0/awsRequestId").asText()).isEqualTo("aws-request-1");
        assertThat(result.at("/steps/1/status").asText()).isEqualTo("SKIPPED");
        assertThat(result.toString()).doesNotContain("secret-in-provider-message");
        verify(clients,never()).accountId(any(),any());verifyNoInteractions(probes);
    }
    @Test void identifiesVersionInventoryPermissionRatherThanGenericForbidden(){
        doThrow(S3Exception.builder().statusCode(403).build()).when(probes).preflight(any(),any(),anyString(),any());
        var result=new ObjectMapper().valueToTree(checks.test(row,new StorageProbeVerifier.Deadline()));
        assertThat(result.at("/steps/0/status").asText()).isEqualTo("PASSED");
        assertThat(result.at("/steps/2/requiredActions/0").asText()).isEqualTo("s3:ListBucketVersions");
        assertThat(result.at("/steps/2/status").asText()).isEqualTo("FAILED");
    }
    @Test void identityFailureDoesNotRecommendGrantingGetCallerIdentity(){
        when(clients.accountId(any(),any())).thenThrow(software.amazon.awssdk.core.exception.SdkClientException.create("timeout",new java.net.SocketTimeoutException()));
        var result=new ObjectMapper().valueToTree(checks.test(row,new StorageProbeVerifier.Deadline()));
        assertThat(result.at("/steps/1/operation").asText()).isEqualTo("sts:GetCallerIdentity");
        assertThat(result.at("/steps/1/requiredActions").size()).isZero();
        assertThat(result.at("/steps/1/errorCode").asText()).isEqualTo("TIMEOUT");
    }
    @Test void successfulReadOnlyReportNeverClaimsWritePermissions(){
        var result=new ObjectMapper().valueToTree(checks.test(row,new StorageProbeVerifier.Deadline()));
        assertThat(result.path("steps").size()).isEqualTo(3);
        assertThat(result.at("/steps/2/status").asText()).isEqualTo("PASSED");
        verify(s3).headBucket(any(HeadBucketRequest.class));verify(s3).close();verifyNoMoreInteractions(s3);
    }
}
