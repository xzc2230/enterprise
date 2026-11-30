package com.ruoyi.version.constant;

public final class VersionConstants {

    private VersionConstants() {
    }

    public static final String CONFIG_TYPE_PACKAGE = "package";
    public static final String CONFIG_TYPE_HOT = "hot";

    public static final String STATUS_DRAFT = "draft";
    public static final String STATUS_PUBLISHED = "published";
    public static final String STATUS_OFFLINE = "offline";

    public static final String CACHE_NULL_MARKER = "__VERSION_NULL__";

    public static final int MERCHANT_ENABLED = 1;
    public static final int MERCHANT_DISABLED = 0;

    public static final long LOCK_WAIT_SECONDS = 3;
    public static final long LOCK_LEASE_SECONDS = 10;
}
