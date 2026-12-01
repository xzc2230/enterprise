package com.ruoyi.framework.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class WebSecurityConfigTest {
    @Test
    void corsIsDeniedByDefaultAndUsesOnlyExplicitOrigins() {
        var config = new WebSecurityConfig();
        var request = new MockHttpServletRequest("OPTIONS", "/api/aws/projects");
        assertThat(config.corsConfigurationSource("").getCorsConfiguration(request).getAllowedOrigins()).isEmpty();
        assertThat(config.corsConfigurationSource("https://admin.example.com, https://ops.example.com")
                .getCorsConfiguration(request).getAllowedOrigins())
                .containsExactly("https://admin.example.com", "https://ops.example.com");
    }
}
