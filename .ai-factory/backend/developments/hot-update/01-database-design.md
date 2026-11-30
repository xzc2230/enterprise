---
feature_id: FEATURE-hot-update
status: approved
---

# 热更新 / 强更 — 数据库设计

## 一、表清单

| 表名 | 说明 |
|---|---|
| `tb_version_merchant` | 商户版本服务配置（商户号、接口地址） |
| `tb_version_config` | 整包 / 热更版本配置（按平台、渠道） |

## 二、tb_version_merchant

商户维度：配置该商户客户端使用的版本检查接口路径与基址。

```sql
CREATE TABLE tb_version_merchant (
  id              BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  merchant_no     VARCHAR(32)  NOT NULL COMMENT '商户号',
  version_api_path VARCHAR(128) NOT NULL DEFAULT '/api/v1/version' COMMENT '版本检查接口路径',
  api_base_url    VARCHAR(512)          DEFAULT NULL COMMENT 'API 基址，如 https://api.example.com',
  status          TINYINT      NOT NULL DEFAULT 1 COMMENT '0停用 1启用',
  remark          VARCHAR(500)          DEFAULT NULL COMMENT '备注',
  create_by       VARCHAR(64)           DEFAULT '' COMMENT '创建者',
  create_time     DATETIME              DEFAULT CURRENT_TIMESTAMP,
  update_by       VARCHAR(64)           DEFAULT '',
  update_time     DATETIME              DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  del_flag        CHAR(1)      NOT NULL DEFAULT '0' COMMENT '0正常 2删除',
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_no (merchant_no),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商户版本服务配置';
```

**字段说明**

| 字段 | 管理后台用途 |
|---|---|
| `merchant_no` | 列表筛选、与版本配置关联 |
| `version_api_path` | 运营配置客户端调用的接口路径 |
| `api_base_url` | 展示完整地址：`api_base_url + version_api_path` |
| `status` | 停用后客户端 `/api/v1/version` 返回商户不可用 |

## 三、tb_version_config

版本号与下载地址管理；`config_type` 区分整包与热更。

```sql
CREATE TABLE tb_version_config (
  id                  BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
  merchant_no         VARCHAR(32)   NOT NULL COMMENT '商户号',
  platform            VARCHAR(16)   NOT NULL COMMENT 'android/ios',
  channel             VARCHAR(32)   NOT NULL COMMENT '分发渠道',
  config_type         VARCHAR(16)   NOT NULL COMMENT 'package/hot',
  version             VARCHAR(32)   NOT NULL COMMENT '版本号，如 1.4.0',
  min_version         VARCHAR(32)            DEFAULT NULL COMMENT '最低支持版本，仅 package',
  force_update        TINYINT       NOT NULL DEFAULT 0 COMMENT '0否 1强制',
  download_url        VARCHAR(512)           DEFAULT NULL COMMENT '整包 APK/IPA 或热更 manifest 父路径',
  manifest_url        VARCHAR(512)           DEFAULT NULL COMMENT '热更 project.manifest 完整 URL',
  file_md5            VARCHAR(64)            DEFAULT NULL COMMENT '整包 MD5',
  file_size           BIGINT                 DEFAULT NULL COMMENT '字节',
  title               VARCHAR(128)           DEFAULT NULL COMMENT '更新标题',
  content             TEXT                   DEFAULT NULL COMMENT '更新说明',
  redirect_to_store   TINYINT                DEFAULT 0 COMMENT '整包是否跳转商店，仅 package',
  status              VARCHAR(16)   NOT NULL DEFAULT 'draft' COMMENT 'draft/published/offline',
  publish_time        DATETIME               DEFAULT NULL COMMENT '发布时间',
  create_by           VARCHAR(64)            DEFAULT '',
  create_time         DATETIME               DEFAULT CURRENT_TIMESTAMP,
  update_by           VARCHAR(64)            DEFAULT '',
  update_time         DATETIME               DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  del_flag            CHAR(1)       NOT NULL DEFAULT '0',
  PRIMARY KEY (id),
  KEY idx_merchant_platform_channel (merchant_no, platform, channel, config_type, status),
  KEY idx_publish_time (publish_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='应用版本配置';
```

**业务规则**

1. 发布时将同 `merchant_no + platform + channel + config_type` 下其他 `published` 改为 `offline`。
2. `hot` 类型：`manifest_url` 必填；`download_url` 可选（CDN 根路径）。
3. `package` 类型：`download_url`、`min_version` 必填；`manifest_url` 为空。
4. 版本号比较使用语义化版本（major.minor.patch），与客户端一致。

## 四、Flyway

建议脚本名：`V1.0.0__create_version_tables.sql`

## 五、初始化数据（示例）

```sql
INSERT INTO tb_version_merchant (merchant_no, version_api_path, api_base_url, status, remark)
VALUES ('M10001', '/api/v1/version', 'https://api.game.com', 1, '示例商户');
```
