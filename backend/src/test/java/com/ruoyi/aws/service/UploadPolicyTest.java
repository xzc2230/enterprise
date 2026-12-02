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
}
