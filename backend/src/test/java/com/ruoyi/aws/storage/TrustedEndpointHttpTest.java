package com.ruoyi.aws.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ruoyi.aws.controller.AwsStorageConfigController;
import com.ruoyi.aws.service.AwsStorageConfigService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.net.UnknownHostException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TrustedEndpointHttpTest {
    @ParameterizedTest
    @CsvSource({
            "https://approved.example.test,503,DEPENDENCY_UNAVAILABLE",
            "https://unlisted.example.test,400,INVALID_ARGUMENT",
            "not-an-endpoint,400,INVALID_ARGUMENT"
    })
    void createSeparatesDependencyOutageFromRejectedDestination(String endpoint, int status, String code) throws Exception {
        var policy = new EndpointPolicy("https://approved.example.test", false, new MockEnvironment(),
                host -> { throw new UnknownHostException("private-dns-diagnostic"); });
        try {
            var service = new AwsStorageConfigService(null, null, null, null, policy, null);
            var mvc = MockMvcBuilders.standaloneSetup(new AwsStorageConfigController(service)).build();
            String body = new ObjectMapper().writeValueAsString(Map.of("name", "test", "region", "eu-west-1",
                    "bucket", "approved-bucket", "endpoint", endpoint, "accessKey", "test-key", "secretKey", "test-secret"));
            var result = mvc.perform(post("/api/aws/storage-configs").requestAttr("requestId", "test-request")
                            .contentType("application/json").content(body))
                    .andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code))
                    .andExpect(jsonPath("$.message").value(status == 503 ? "Storage service unavailable" : "Invalid storage configuration"))
                    .andExpect(jsonPath("$.requestId").value("test-request")).andReturn();
            assertThat(result.getResponse().getContentAsString()).doesNotContain("private-dns-diagnostic", "test-secret", endpoint);
        } finally {
            policy.close();
        }
    }
}
