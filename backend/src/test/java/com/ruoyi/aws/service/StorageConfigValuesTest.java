package com.ruoyi.aws.service;

import com.ruoyi.aws.domain.AwsStorageConfig;
import com.ruoyi.aws.dto.StorageConfigRequest;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class StorageConfigValuesTest {
    @Test
    void boundProbeUsesTheSameObjectNamespaceAsOrdinaryFiles() {
        String nonce = java.util.UUID.randomUUID().toString();
        var root = new com.ruoyi.aws.mapper.StorageProbeMapper.Root(1L,"merchant/a/project/b/",0);
        assertThat(StorageProbeVerifier.key(root,nonce))
                .matches("merchant/a/project/b/objects/[0-9]{4}/(?:0[1-9]|1[0-2])/" + nonce);
    }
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
