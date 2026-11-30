---
feature_id: FEATURE-hot-update
title: 热更新与强更版本管理
status: approved
ai_status: approved
owner: TODO
priority: P1
created_at: 2026-06-08
updated_at: 2026-06-08
figma_url: ""
---

# 热更新与强更版本管理

## 1. 基本信息

| 项 | 内容 |
|---|---|
| 功能名称 | 热更新 / 强更版本管理 |
| 使用端 | Cocos 客户端 + RuoYi 管理后台 |
| 优先级 | P1 |
| 负责人 | TODO |

## 2. 需求背景

游戏客户端需按商户号、平台、渠道获取整包与热更版本配置；运营需在管理后台维护商户版本检查接口地址及版本号、下载地址，并支持草稿发布流程。

## 3. 页面

| 页面 | 路由 | 说明 |
|---|---|---|
| 商户接口配置 | `/version/merchant` | 商户号 + API 地址 |
| 版本号管理 | `/version/config` | 整包/热更版本 CRUD |

## 4. 权限

| 角色 | 权限码 | 说明 |
|---|---|---|
| 运营 | `version:merchant:*` | 商户接口配置 |
| 运营 | `version:config:*` | 版本配置 |

## 5. 接口

| 接口 | 方法 | 路径 | 说明 |
|---|---|---|---|
| 版本检查 | GET | `/api/v1/version` | 客户端，需 merchantNo |
| 商户配置 CRUD | * | `/admin-api/version/merchant/**` | 管理端 |
| 版本配置 CRUD | * | `/admin-api/version/config/**` | 管理端 |

## 6. 业务逻辑

### 主流程

1. 运营配置商户号与版本检查 API 地址
2. 运营按商户+平台+渠道维护 package/hot 草稿
3. 发布时同维度旧 published 自动 offline
4. 客户端带 merchantNo 拉取已发布配置

### 异常流程

| 场景 | 处理 |
|---|---|
| 商户停用 | 客户端返回 40401 |
| 删除商户 | 存在版本配置时禁止 |
| 发布草稿缺字段 | 40003 |

## 7. 数据库

| 表 | 说明 | 新增/修改 |
|---|---|---|
| tb_version_merchant | 商户接口配置 | 新增 |
| tb_version_config | 版本配置 | 新增 |

## 8. Redis

| Key | TTL | 说明 |
|---|---|---|
| `version:cfg:{merchantNo}:{platform}:{channel}` | 5min | 客户端查询缓存 |
| `version:merchant:{merchantNo}` | 10min | 商户状态缓存 |

## 12. 验收标准

- [ ] 管理端可按商户号管理 API 地址与版本号
- [ ] 客户端 `/api/v1/version` 返回 package + hot
- [ ] 发布/复制/删草稿流程正确
- [ ] 权限与菜单一致
