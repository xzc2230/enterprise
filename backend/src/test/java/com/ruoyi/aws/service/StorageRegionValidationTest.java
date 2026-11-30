package com.ruoyi.aws.service;

import com.ruoyi.aws.dto.StorageConfigRequest;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StorageRegionValidationTest {
    @Test
    void rejectsUnknownRegionBeforeConstructingAnSdkRegion() {
        var request = new StorageConfigRequest();
        request.name = "example";
        request.region = "unknown-region-1";
        request.bucket = "example-bucket";
        request.accessKey = "test-access";
        request.secretKey = "test-secret";
        assertThatThrownBy(() -> StorageConfigValues.validate(request, true))
                .isInstanceOf(StorageFailure.class);
    }
}
