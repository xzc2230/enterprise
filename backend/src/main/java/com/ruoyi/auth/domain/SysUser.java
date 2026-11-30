package com.ruoyi.auth.domain;

public record SysUser(Long userId, String userName, String password) {
    @Override
    public String toString() {
        return "SysUser[userId=" + userId + "]";
    }
}
