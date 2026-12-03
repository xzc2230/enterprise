package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsStorageConfig;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorageCallTraceTest {
    @Test void preservesOriginalExceptionAndIdentifiesExactVersionPermission() {
        var raw=mock(S3Client.class);var row=new AwsStorageConfig();row.setBucket("bucket");row.setRegion("ap-southeast-1");
        var denied=S3Exception.builder().statusCode(403).requestId("request-1").message("secret-provider-message").build();
        when(raw.deleteObject(any(DeleteObjectRequest.class))).thenThrow(denied);
        var trace=new StorageCallTrace(row,"历史探针清理");var client=trace.wrap(raw);
        assertThatThrownBy(()->client.deleteObject(DeleteObjectRequest.builder().bucket("bucket").key("root/probe").versionId("v1").build())).isSameAs(denied);
        var step=trace.failure(denied).getFirst();
        assertThat(step.operation()).isEqualTo("s3:DeleteObject");
        assertThat(step.requiredActions()).containsExactly("s3:DeleteObjectVersion");
        assertThat(step.resource()).isEqualTo("arn:aws:s3:::bucket/root/probe");
        assertThat(step.awsRequestId()).isEqualTo("request-1");
        assertThat(step.toString()).doesNotContain("secret-provider-message");
        assertThat(trace.failure(new IllegalStateException())).isEmpty();
    }
}
