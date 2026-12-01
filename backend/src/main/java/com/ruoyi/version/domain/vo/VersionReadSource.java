package com.ruoyi.version.domain.vo;

/** Authoritative cache stamp. Zero project ID reads legacy data, a negative ID denotes a disabled project. */
public record VersionReadSource(long projectId,long merchantId,long generation,String contentStamp,boolean enabled) {
    public static VersionReadSource missing() { return new VersionReadSource(0,0,0,"",false); }
}
