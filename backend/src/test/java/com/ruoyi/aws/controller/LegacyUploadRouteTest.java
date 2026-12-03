package com.ruoyi.aws.controller;

import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.security.access.prepost.PreAuthorize;
import static org.assertj.core.api.Assertions.*;

class LegacyUploadRouteTest {
    @Test void directLifecycleIsExposedUnderOriginalNamespaceWithEitherUploadPermission(){
        assertThat(AwsUploadController.class.getAnnotation(RequestMapping.class).value()).contains("/version/upload","/api/aws/uploads");
        assertThat(AwsUploadController.class.getAnnotation(PreAuthorize.class).value()).contains("version:config:edit","aws:file:upload");
    }
}
