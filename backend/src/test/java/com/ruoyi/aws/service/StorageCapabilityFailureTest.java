package com.ruoyi.aws.service;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class StorageCapabilityFailureTest {
    @Test void pendingRetainsConflictContractButExplainsReconciliation() {
        var failure=StorageFailure.continuation();
        assertThat(failure.code()).isEqualTo("CONFLICT");
        assertThat(failure.detail().reason()).isEqualTo("STORAGE_VERIFICATION_PENDING");
    }
    @Test void distinguishesCleanupDenialFromApplicationAuthorization() {
        var failure=StorageFailure.verification(new StorageConnectionCheck.Outcome("CLEANUP_FORBIDDEN",null));
        assertThat(failure.status().value()).isEqualTo(409);
        assertThat(failure.detail().reason()).isEqualTo("STORAGE_CLEANUP_FORBIDDEN");
        assertThat(failure.getMessage()).doesNotContain("secret");
    }
    @Test void projectResponseCarriesDiagnosticMetadataAndOriginalConflictCode() {
        var step=new com.ruoyi.aws.dto.StorageDiagnosticStep("项目校验","s3:DeleteObject",java.util.List.of("s3:DeleteObjectVersion"),"arn:aws:s3:::bucket/probe","FAILED","FORBIDDEN","aws-request","核对权限",1);
        var failure=StorageFailure.verification(new StorageConnectionCheck.Outcome("FORBIDDEN",null,java.util.List.of(step)));
        var request=org.mockito.Mockito.mock(jakarta.servlet.http.HttpServletRequest.class);
        org.mockito.Mockito.when(request.getAttribute("requestId")).thenReturn("app-request");
        var body=new com.ruoyi.aws.controller.AwsProjectController(null).error(failure,request).getBody();
        var json=new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(body);
        assertThat(json.path("code").asText()).isEqualTo("CONFLICT");
        assertThat(json.at("/detail/steps/0/requiredActions/0").asText()).isEqualTo("s3:DeleteObjectVersion");
        assertThat(json.path("requestId").asText()).isEqualTo("app-request");
    }
}
