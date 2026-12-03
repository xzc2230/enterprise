package com.ruoyi.aws.service;

import com.ruoyi.version.controller.admin.VersionConfigAdminController;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class LegacyVersionConfigContractTest {
    @Test void oldControllerUsesUnifiedReleaseFacadeInsteadOfLegacyTableService() {
        assertThat(VersionConfigAdminController.class.getConstructors()[0].getParameterTypes()[0].getSimpleName())
            .isEqualTo("LegacyVersionConfigService");
    }
}
