package com.ruoyi.auth.mapper;

import com.ruoyi.auth.domain.SysUser;
import java.util.List;
import java.util.Set;

public interface SysUserMapper {
    SysUser findActiveUser(String username);
    String findActiveUsername(long userId);
    Set<String> permissions(long userId);
    List<String> merchantNos(long userId);
    List<Long> projectIds(long userId);
}
