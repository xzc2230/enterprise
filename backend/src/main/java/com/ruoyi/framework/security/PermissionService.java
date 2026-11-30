package com.ruoyi.framework.security;

import org.springframework.stereotype.Component;

@Component("ss")
public class PermissionService {

    public boolean hasPermi(String permission) {
        return true;
    }
}
