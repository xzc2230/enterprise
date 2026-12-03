package com.ruoyi.aws.service;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.mapper.AwsStorageConfigMapper;
import com.ruoyi.aws.storage.S3ClientFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.*;

class StorageIdentityServiceTest {
    final AwsStorageConfigMapper configs=mock(AwsStorageConfigMapper.class);
    final S3ClientFactory clients=mock(S3ClientFactory.class);
    final AwsStorageConfig row=new AwsStorageConfig();
    final StorageIdentityService service=new StorageIdentityService(configs,clients,"ChecksumRole");
    @BeforeEach void setup(){SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new LoginUser(1L,"admin",Set.of()),null,List.of()));row.setId(3L);row.setConfigVersion(1L);row.setRegion("ap-southeast-1");row.setVerifiedAccountId("123456789012");row.setAccessKeyCiphertext("private-cipher");when(configs.selectVisible(3,1,true)).thenReturn(row);when(clients.callerIdentity(any(),any())).thenReturn(GetCallerIdentityResponse.builder().account("123456789012").arn("arn:aws:iam::123456789012:user/team/app").build());}
    @AfterEach void clear(){SecurityContextHolder.clearContext();}
    @Test void returnsActualIamUserAndRoleWithoutCredentials(){var response=service.identify(3);assertThat(response.success()).isTrue();assertThat(response.principalArn()).isEqualTo("arn:aws:iam::123456789012:user/team/app");assertThat(response.roleName()).isEqualTo("ChecksumRole");assertThat(new ObjectMapper().valueToTree(response).toString()).doesNotContain("private-cipher","accessKey","secretKey");}
    @Test void inaccessibleConfigurationCannotResolveItsIdentity(){when(configs.selectVisible(3,1,true)).thenReturn(null);assertThatThrownBy(()->service.identify(3)).isInstanceOf(StorageFailure.class);verifyNoInteractions(clients);}
    @Test void mismatchedAccountCannotAutofillAReplacementPrincipal(){when(clients.callerIdentity(any(),any())).thenReturn(GetCallerIdentityResponse.builder().account("999999999999").arn("arn:aws:iam::999999999999:user/app").build());var response=service.identify(3);assertThat(response.success()).isFalse();assertThat(response.principalArn()).isNull();assertThat(response.errorCode()).isEqualTo("ACCOUNT_MISMATCH");}
    @Test void providerErrorsAreSanitized(){when(clients.callerIdentity(any(),any())).thenThrow(software.amazon.awssdk.core.exception.SdkClientException.create("private-error",new java.net.SocketTimeoutException()));var response=service.identify(3);assertThat(response.errorCode()).isEqualTo("TIMEOUT");assertThat(new ObjectMapper().valueToTree(response).toString()).doesNotContain("private-error","private-cipher");}
    @Test void identityIsDiscardedIfCredentialsChangedDuringTheRequest(){var changed=new AwsStorageConfig();changed.setConfigVersion(2L);when(configs.selectVisible(3,1,true)).thenReturn(row,changed);var response=service.identify(3);assertThat(response.success()).isFalse();assertThat(response.principalArn()).isNull();assertThat(response.errorCode()).isEqualTo("CONFIGURATION_CHANGED");}
}
