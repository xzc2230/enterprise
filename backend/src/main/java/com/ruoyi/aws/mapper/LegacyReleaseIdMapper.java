package com.ruoyi.aws.mapper;

import org.apache.ibatis.annotations.Param;

public interface LegacyReleaseIdMapper {
    record Mapping(long id, Long releaseId) {}
    Mapping find(@Param("id") long id);
    boolean unimportedAccessible(@Param("id") long id,@Param("user") long user);
    Long apiId(@Param("release") long release);
    int ensure(@Param("release") long release);
}
