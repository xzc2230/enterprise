package com.ruoyi.version.constant;

/**
 * 版本配置常量
 */
public final class VersionConstants {

    private VersionConstants() {
    }

    public static final String CONFIG_TYPE_PACKAGE = "package";
    public static final String CONFIG_TYPE_HOT = "hot";

    public static final String STATUS_DRAFT = "draft";
    public static final String STATUS_PUBLISHED = "published";
    public static final String STATUS_OFFLINE = "offline";

    public static final String CACHE_MERCHANT_PREFIX = "version:merchant:";
    public static final String CACHE_CONFIG_PREFIX = "version:cfg:";

    public static final int MERCHANT_ENABLED = 1;
    public static final int MERCHANT_DISABLED = 0;
}
