---
feature_id: FEATURE-hot-update
status: approved
---

# 热更新 / 强更 — 管理后台后端设计

> 客户端版本检查接口见：[强更热更新接口.md](../强更热更新接口.md)

## 一、模块范围

新增：

* `version-service`（或合入现有 `app-service`）— 客户端版本查询 + 管理后台 CRUD
* 管理后台菜单与权限：`version:merchant:*`、`version:config:*`

禁止修改：

* 用户、钱包等无关模块

## 二、核心模型

管理维度：**商户号 → 平台 + 渠道 → 整包 / 热更版本配置**

| 维度 | 说明 |
|---|---|
| `merchantNo` | 商户号，多租户隔离；客户端与管理端均以该字段定位配置 |
| `versionApiPath` | 该商户客户端调用的版本检查路径，默认 `/api/v1/version` |
| `apiBaseUrl` | 可选，商户对外 API 基址（仅展示/导出，便于运营核对完整 URL） |
| `platform` | `android` / `ios` |
| `channel` | `appstore` / `huawei` / `xiaomi` / `official` 等 |
| `configType` | `package`（整包强更）/ `hot`（热更新） |

同一 `merchantNo + platform + channel + configType` 仅允许 **一条已发布（published）** 配置生效；草稿可有多条。

## 三、管理后台接口设计

| 接口 | 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|---|
| 商户配置列表 | GET | `/admin-api/version/merchant/list` | `version:merchant:list` | 分页，支持 merchantNo 模糊 |
| 商户配置详情 | GET | `/admin-api/version/merchant/{id}` | `version:merchant:query` | |
| 新增商户配置 | POST | `/admin-api/version/merchant` | `version:merchant:add` | |
| 修改商户配置 | PUT | `/admin-api/version/merchant` | `version:merchant:edit` | |
| 删除商户配置 | DELETE | `/admin-api/version/merchant/{ids}` | `version:merchant:remove` | 有关联版本配置时禁止删除 |
| 版本配置列表 | GET | `/admin-api/version/config/list` | `version:config:list` | 按 merchantNo / platform / channel / configType / status 筛选 |
| 版本配置详情 | GET | `/admin-api/version/config/{id}` | `version:config:query` | |
| 新增版本配置 | POST | `/admin-api/version/config` | `version:config:add` | 默认 `draft` |
| 修改版本配置 | PUT | `/admin-api/version/config` | `version:config:edit` | 已发布仅允许改 title/content 等非版本字段（或走新版本） |
| 发布版本配置 | PUT | `/admin-api/version/config/{id}/publish` | `version:config:publish` | 同事务下架同维度旧 published |
| 删除版本配置 | DELETE | `/admin-api/version/config/{ids}` | `version:config:remove` | 仅 draft 可删 |
| 复制版本配置 | POST | `/admin-api/version/config/{id}/copy` | `version:config:add` | 复制为 draft，便于升版 |

详细请求/响应见：`.ai-factory/api/contracts/hot-update-admin-api.md`

## 四、客户端版本检查接口（补充）

在 [强更热更新接口.md](../强更热更新接口.md) 基础上增加商户识别：

**请求头（推荐）**

| 字段 | 必填 | 说明 |
|---|---|---|
| `X-Merchant-No` | 是 | 商户号 |

**或 Query**

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `merchantNo` | string | 是 | 与 Header 二选一，Header 优先 |

服务端根据 `merchantNo + platform + channel` 查询 **已发布** 的 package / hot 配置组装响应；商户未配置或已停用时返回 `code=40401`。

## 五、数据库设计

见 [01-database-design.md](./01-database-design.md)

## 六、缓存设计

是否需要 Redis：**是**

| Key | TTL | 说明 |
|---|---|---|
| `version:cfg:{merchantNo}:{platform}:{channel}` | 5min | 已发布的 package+hot 聚合 JSON；发布/编辑 published 时删除 |
| `version:merchant:{merchantNo}` | 10min | 商户启用状态 + apiPath；停用时删除 |

客户端 `/api/v1/version` 优先读缓存，miss 回源 DB 并回填。

## 七、Kafka 设计

是否需要：**否**（首期无跨服务同步需求）

## 八、Nacos 配置

```yaml
version.cache.ttl-seconds: 300
version.default-api-path: /api/v1/version
```

## 九、XXL-JOB

是否需要：**否**

可选后续：清理历史 draft 超过 90 天记录。

## 十、风险点

| 风险 | 缓解 |
|---|---|
| 误发布错误版本导致全量强更 | 发布二次确认 + 操作审计日志；支持快速复制旧版并重新发布 |
| 商户号写错客户端拿不到配置 | 管理端保存时校验 merchantNo 在商户主数据存在 |
| CDN 地址填错 | 保存时 URL 格式校验；可选 HEAD 探测 manifest（异步，不阻塞保存） |

## 十一、开发边界

允许修改：

* version 相关 Controller / Service / Mapper / Flyway
* admin-api OpenAPI 与 contracts
* RuoYi 菜单 SQL（版本管理一级菜单）

禁止修改：

* 与版本无关的业务表与接口
