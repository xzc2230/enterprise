package com.ruoyi.framework.security;

import com.ruoyi.auth.security.LoginUser;
import org.springframework.stereotype.Component;

@Component("ss")
public class PermissionService {

    public boolean hasPermi(String permission) {
        return permission != null && !permission.isBlank() && LoginUser.current()
                .map(user -> user.permissions().contains(permission) || user.permissions().contains("*:*:*"))
                .orElse(false);
    }
}
