package com.ruoyi.aws.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.domain.AwsValues.EnabledStatus;
import com.ruoyi.aws.domain.AwsValues.Provider;
import com.ruoyi.aws.dto.StorageConfigRequest;
import com.ruoyi.aws.dto.StorageConfigResponse;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class StorageConfigJsonTest {
    @Test
    void serializesOnlyPresentResponseFieldsAndKeepsCredentialInputsWriteOnly() {
        var json = new ObjectMapper();
        var response = new StorageConfigResponse(1,"name","us-east-1","bucket",null,null,false,EnabledStatus.ENABLED,
                true,null,Provider.AWS_S3,false,true,false,null,null);
        JsonNode detail = json.valueToTree(response);
        for (String field : new String[]{"accessKey","secretKey","accountId","endpoint","kmsKeyId","lastTestTime","lastTestResult"}) {
            assertThat(detail.has(field)).as(field).isFalse();
        }
        var request = new StorageConfigRequest();
        request.accessKey = UUID.randomUUID().toString();
        request.secretKey = UUID.randomUUID().toString();
        JsonNode input = json.valueToTree(request);
        assertThat(input.has("accessKey") || input.has("secretKey")).isFalse();
        assertThat(request.toString().contains(request.accessKey) || request.toString().contains(request.secretKey)).isFalse();
    }
}
