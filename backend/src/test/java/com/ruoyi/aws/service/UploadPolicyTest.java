package com.ruoyi.aws.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.dto.UploadInitiateRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UploadPolicyTest {
    private final UploadPolicy policy = new UploadPolicy(10_737_418_240L, defaultAllowedTypes());

    private static String defaultAllowedTypes() {
        var annotation = UploadPolicy.class.getDeclaredConstructors()[0].getParameters()[1].getAnnotation(Value.class);
        var expression = annotation.value();
        return expression.substring(expression.indexOf(':') + 1, expression.length() - 1);
    }

    @Test
    void acceptsPngFileManagerUpload() throws Exception {
        var body = new ObjectMapper().readTree("""
                {"projectId":1,"folderId":2,"displayName":"39-old-public-debug.png",
                 "contentType":"image/png","sizeBytes":2117700,
                 "sha256":"b70881c0c3ec2fcd5113831f854c7bfc6824e7b65068ed5bdb3796483fd2af03"}
                """);
        assertThat(policy.validate(UploadInitiateRequest.parse(body))).isEqualTo("png");
    }

    @Test
    void rejectsMismatchedImageMimeType() {
        var request = new UploadInitiateRequest(1, 2, "image.png", "image/jpeg", 1,
                "b70881c0c3ec2fcd5113831f854c7bfc6824e7b65068ed5bdb3796483fd2af03", null);
        assertThatThrownBy(() -> policy.validate(request)).isInstanceOf(StorageFailure.class);
    }

    @Test
    void acceptsWindowsZipMimeTypeFromReportedRequest() throws Exception {
        var body = new ObjectMapper().readTree("""
                {"projectId":2,"folderId":5,"displayName":"cc-switch-v4.0.21.zip",
                 "contentType":"application/x-zip-compressed","sizeBytes":36754318,
                 "sha256":"25fe8aee108251366fa47cbcb3fd57ed37e079e49627aa2983fd113da745d423"}
                """);
        assertThat(policy.validate(UploadInitiateRequest.parse(body))).isEqualTo("zip");
    }

    @Test
    void reportsSpecificPolicyRejection() {
        var hash = "25fe8aee108251366fa47cbcb3fd57ed37e079e49627aa2983fd113da745d423";
        assertThatThrownBy(() -> policy.validate(new UploadInitiateRequest(2,5,"file.zip","image/png",1,hash,null)))
                .isInstanceOf(StorageFailure.class).hasMessageContaining("文件类型");
        assertThatThrownBy(() -> policy.validate(new UploadInitiateRequest(2,5,"file.zip","application/zip",10_737_418_241L,hash,null)))
                .isInstanceOf(StorageFailure.class).hasMessageContaining("文件大小");
        assertThatThrownBy(() -> policy.validate(new UploadInitiateRequest(2,5,"file.zip","application/zip",1,"bad",null)))
                .isInstanceOf(StorageFailure.class).hasMessageContaining("SHA-256");
        assertThatThrownBy(() -> policy.validate(new UploadInitiateRequest(2,5,"file.zip","application/zip",1,hash,"bad")))
                .isInstanceOf(StorageFailure.class).hasMessageContaining("MD5");
    }

    @Test
    void retainsCanonicalZipSupportAndExplicitAdministratorRestrictions() {
        var hash = "25fe8aee108251366fa47cbcb3fd57ed37e079e49627aa2983fd113da745d423";
        for (String mime : java.util.List.of("application/zip", "application/octet-stream")) {
            assertThat(policy.validate(new UploadInitiateRequest(2,5,"file.zip",mime,36754318,hash,null))).isEqualTo("zip");
        }
        var alias = new UploadInitiateRequest(2,5,"file.zip","application/x-zip-compressed",1,hash,null);
        assertThatThrownBy(() -> new UploadPolicy(1024,"png=image/png").validate(alias))
                .isInstanceOfSatisfying(StorageFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo("INVALID_ARGUMENT");
                    assertThat(failure.detail().reason()).isEqualTo("UPLOAD_TYPE_NOT_ALLOWED");
                });
        assertThatThrownBy(() -> policy.validate(new UploadInitiateRequest(2,5,"file.png",alias.contentType(),1,hash,null)))
                .isInstanceOf(StorageFailure.class);
    }

    @Test
    void returnsPolicyReasonThroughUploadController() {
        var failure = StorageFailure.invalidUpload("UPLOAD_TYPE_NOT_ALLOWED", "文件类型不允许");
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute("requestId", "zip-test-request");
        var response = new com.ruoyi.aws.controller.AwsUploadController(null).error(failure,request);
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().requestId()).isEqualTo("zip-test-request");
        assertThat(response.getBody().detail()).isEqualTo(failure.detail());
    }
}
