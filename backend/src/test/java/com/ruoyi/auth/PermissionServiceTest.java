package com.ruoyi.auth;

import com.ruoyi.common.core.controller.BaseController;
import com.ruoyi.framework.security.PermissionService;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;

import static org.assertj.core.api.Assertions.*;

class PermissionServiceTest extends BaseController {
    @Test
    void noPrincipalHasNoPermissions() {
        assertThat(new PermissionService().hasPermi("aws:project:list")).isFalse();
    }

    @Test
    void noPrincipalCannotSupplyAnAuditUsername() {
        assertThatThrownBy(this::getUsername).isInstanceOf(AuthenticationCredentialsNotFoundException.class);
    }
}
