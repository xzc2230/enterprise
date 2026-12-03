package com.ruoyi.aws.controller;

import com.ruoyi.auth.security.LoginUser;
import com.ruoyi.aws.dto.UploadInitiateResponse;
import com.ruoyi.aws.service.AwsMultipartUploadService;
import com.ruoyi.framework.security.PermissionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class LegacyUploadPermissionTest {
    @Configuration @EnableMethodSecurity(proxyTargetClass=true)
    static class Config {
        @Bean(name="ss") PermissionService permissions(){return new PermissionService();}
        @Bean AwsMultipartUploadService uploads(){return mock(AwsMultipartUploadService.class);}
        @Bean AwsUploadController controller(AwsMultipartUploadService uploads){return new AwsUploadController(uploads);}
    }
    AnnotationConfigApplicationContext context;
    AwsUploadController controller;
    AwsMultipartUploadService uploads;
    @BeforeEach void setup(){context=new AnnotationConfigApplicationContext(Config.class);controller=context.getBean(AwsUploadController.class);uploads=context.getBean(AwsMultipartUploadService.class);}
    @AfterEach void clear(){SecurityContextHolder.clearContext();context.close();}
    void login(String permission){var user=new LoginUser(7L,"test",Set.of(permission));SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user,null,List.of()));}
    @Test void eitherLegacyOrCurrentUploadPermissionCanInvokeSameScopedLifecycle() throws Exception {
        var body=new ObjectMapper().readTree("{\"projectId\":1,\"folderId\":2,\"displayName\":\"a.zip\",\"contentType\":\"application/zip\",\"sizeBytes\":1,\"sha256\":\""+"a".repeat(64)+"\"}");
        when(uploads.initiate(any(),anyString(),any())).thenReturn(new UploadInitiateResponse(3,"4",16));
        for(String permission:List.of("version:config:edit","aws:file:upload")) {
            login(permission);assertThat(controller.initiate(body,"key").data().fileId()).isEqualTo(3);
        }
        verify(uploads,times(2)).initiate(argThat(r->r.projectId()==1 && r.folderId()==2),eq("key"),any());
    }
    @Test void unrelatedPermissionCannotReachLifecycle(){
        login("version:config:query");
        assertThatThrownBy(()->controller.initiate(null,"key")).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verifyNoInteractions(uploads);
    }
}
