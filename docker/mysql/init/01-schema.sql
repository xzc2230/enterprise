-- 版本平台数据库初始化（与 Flyway V1.0.0 一致）
-- 用途：纯 DBA 手工建库，或 MySQL 容器首次启动自动执行
-- 若 Java 应用启用 Flyway，表已存在时会跳过（IF NOT EXISTS）

SET NAMES utf8mb4;
SET FOREIGN_KEY_CHECKS = 0;

CREATE TABLE IF NOT EXISTS tb_version_merchant (
  id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  merchant_no      VARCHAR(32)  NOT NULL COMMENT '商户号',
  version_api_path VARCHAR(128) NOT NULL DEFAULT '/api/v1/version' COMMENT '版本检查接口路径',
  api_base_url     VARCHAR(512)          DEFAULT NULL COMMENT 'API基址',
  status           TINYINT      NOT NULL DEFAULT 1 COMMENT '0停用 1启用',
  remark           VARCHAR(500)          DEFAULT NULL COMMENT '备注',
  create_by        VARCHAR(64)           DEFAULT '' COMMENT '创建者',
  create_time      DATETIME              DEFAULT CURRENT_TIMESTAMP,
  update_by        VARCHAR(64)           DEFAULT '',
  update_time      DATETIME              DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  del_flag         CHAR(1)      NOT NULL DEFAULT '0' COMMENT '0正常 2删除',
  PRIMARY KEY (id),
  UNIQUE KEY uk_merchant_no (merchant_no),
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='商户版本服务配置';

CREATE TABLE IF NOT EXISTS tb_version_config (
  id                BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
  merchant_no       VARCHAR(32)   NOT NULL COMMENT '商户号',
  platform          VARCHAR(16)   NOT NULL COMMENT 'android/ios',
  channel           VARCHAR(32)   NOT NULL COMMENT '分发渠道',
  config_type       VARCHAR(16)   NOT NULL COMMENT 'package/hot',
  version           VARCHAR(32)   NOT NULL COMMENT '版本号',
  min_version       VARCHAR(32)            DEFAULT NULL COMMENT '最低支持版本',
  force_update      TINYINT       NOT NULL DEFAULT 0 COMMENT '0否 1强制',
  download_url      VARCHAR(512)           DEFAULT NULL COMMENT '整包下载地址',
  manifest_url      VARCHAR(512)           DEFAULT NULL COMMENT '热更manifest',
  file_md5          VARCHAR(64)            DEFAULT NULL COMMENT '整包MD5',
  file_size         BIGINT                 DEFAULT NULL COMMENT '字节',
  title             VARCHAR(128)           DEFAULT NULL COMMENT '更新标题',
  content           TEXT                   DEFAULT NULL COMMENT '更新说明',
  redirect_to_store TINYINT                DEFAULT 0 COMMENT '跳转商店',
  status            VARCHAR(16)   NOT NULL DEFAULT 'draft' COMMENT 'draft/published/offline',
  publish_time      DATETIME               DEFAULT NULL COMMENT '发布时间',
  create_by         VARCHAR(64)            DEFAULT '',
  create_time       DATETIME               DEFAULT CURRENT_TIMESTAMP,
  update_by         VARCHAR(64)            DEFAULT '',
  update_time       DATETIME               DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  del_flag          CHAR(1)       NOT NULL DEFAULT '0',
  PRIMARY KEY (id),
  KEY idx_merchant_platform_channel (merchant_no, platform, channel, config_type, status),
  KEY idx_publish_time (publish_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='应用版本配置';

SET FOREIGN_KEY_CHECKS = 1;
