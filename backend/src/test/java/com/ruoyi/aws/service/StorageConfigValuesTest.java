package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.dto.StorageConfigRequest;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class StorageConfigValuesTest {
    @Test
    void keepsPinnedBytesForEquivalentLegacyEndpoint() {
        var row = new AwsStorageConfig();
        row.setEndpoint("https://EXAMPLE.test:443/");
        row.setRegion("us-east-1");
        row.setBucket("bucket-one");
        var request = new StorageConfigRequest();
        request.endpoint = "https://example.test";
        request.region = row.getRegion();
        request.bucket = row.getBucket();
        assertThat(StorageConfigValues.destinationChanged(row,request)).isFalse();
        StorageConfigValues.apply(row,request);
        assertThat(row.getEndpoint()).isEqualTo("https://EXAMPLE.test:443/");
    }
}
