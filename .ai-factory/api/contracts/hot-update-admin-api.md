---
feature_id: FEATURE-hot-update
status: draft
---

# 热更新管理后台 API

Base Path: `/admin-api`

通用响应：

```json
{
  "code": 200,
  "msg": "操作成功",
  "rows": [],
  "total": 0
}
```

---

## 一、商户版本服务配置

### 1.1 商户配置列表

```txt
GET /admin-api/version/merchant/list
```

**Query**

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| merchantNo | string | 否 | 商户号模糊 |
| status | int | 否 | 0停用 1启用 |
| pageNum | int | 是 | |
| pageSize | int | 是 | |

**Response rows 元素**

```json
{
  "id": 1,
  "merchantNo": "M10001",
  "versionApiPath": "/api/v1/version",
  "apiBaseUrl": "https://api.game.com",
  "fullApiUrl": "https://api.game.com/api/v1/version",
  "status": 1,
  "remark": "",
  "createTime": "2026-06-08 10:00:00",
  "updateTime": "2026-06-08 10:00:00"
}
```

### 1.2 新增商户配置

```txt
POST /admin-api/version/merchant
```

**Body**

```json
{
  "merchantNo": "M10001",
  "versionApiPath": "/api/v1/version",
  "apiBaseUrl": "https://api.game.com",
  "status": 1,
  "remark": ""
}
```

### 1.3 修改商户配置

```txt
PUT /admin-api/version/merchant
```

**Body**：同新增，含 `id`。

### 1.4 删除商户配置

```txt
DELETE /admin-api/version/merchant/{ids}
```

---

## 二、版本配置（整包 / 热更）

### 2.1 版本配置列表

```txt
GET /admin-api/version/config/list
```

**Query**

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| merchantNo | string | 否 | 商户号 |
| platform | string | 否 | android / ios |
| channel | string | 否 | 渠道 |
| configType | string | 否 | package / hot |
| status | string | 否 | draft / published / offline |
| pageNum | int | 是 | |
| pageSize | int | 是 | |

**Response rows 元素（package 示例）**

```json
{
  "id": 10,
  "merchantNo": "M10001",
  "platform": "android",
  "channel": "official",
  "configType": "package",
  "version": "1.4.0",
  "minVersion": "1.2.0",
  "forceUpdate": false,
  "downloadUrl": "https://cdn.game.com/apk/jackpot-daily-v1.4.0.apk",
  "manifestUrl": null,
  "fileMd5": "a1b2c3...",
  "fileSize": 125829120,
  "title": "新版本来袭！",
  "content": "更新说明",
  "redirectToStore": true,
  "status": "published",
  "publishTime": "2026-06-08 12:00:00"
}
```

**Response rows 元素（hot 示例）**

```json
{
  "id": 11,
  "merchantNo": "M10001",
  "platform": "android",
  "channel": "official",
  "configType": "hot",
  "version": "1.3.3",
  "minVersion": null,
  "forceUpdate": false,
  "downloadUrl": null,
  "manifestUrl": "https://cdn.game.com/hotupdate/android/v1.3.3/project.manifest",
  "fileMd5": null,
  "fileSize": 15728640,
  "title": "资源更新",
  "content": "热更说明",
  "redirectToStore": null,
  "status": "published",
  "publishTime": "2026-06-08 12:00:00"
}
```

### 2.2 新增版本配置

```txt
POST /admin-api/version/config
```

**Body（package）**

```json
{
  "merchantNo": "M10001",
  "platform": "android",
  "channel": "official",
  "configType": "package",
  "version": "1.4.0",
  "minVersion": "1.2.0",
  "forceUpdate": false,
  "downloadUrl": "https://cdn.game.com/apk/jackpot-daily-v1.4.0.apk",
  "fileMd5": "a1b2c3d4e5f6",
  "fileSize": 125829120,
  "title": "新版本来袭！",
  "content": "更新说明",
  "redirectToStore": true
}
```

**Body（hot）**

```json
{
  "merchantNo": "M10001",
  "platform": "android",
  "channel": "official",
  "configType": "hot",
  "version": "1.3.3",
  "forceUpdate": false,
  "manifestUrl": "https://cdn.game.com/hotupdate/android/v1.3.3/project.manifest",
  "fileSize": 15728640,
  "title": "资源更新",
  "content": "热更说明"
}
```

### 2.3 修改版本配置

```txt
PUT /admin-api/version/config
```

**Body**：含 `id`；`draft` 可改全部字段；`published` 建议仅改文案类字段，改版本号应新建 draft 再发布。

### 2.4 发布版本配置

```txt
PUT /admin-api/version/config/{id}/publish
```

**Response**

```json
{
  "code": 200,
  "msg": "发布成功"
}
```

**Errors**

| code | msg | 场景 |
|---|---|---|
| 40001 | 配置不存在 | id 无效 |
| 40002 | 仅草稿可发布 | status 非 draft |
| 40003 | 必填字段缺失 | 如 hot 缺 manifestUrl |

### 2.5 复制为草稿

```txt
POST /admin-api/version/config/{id}/copy
```

复制已发布或已下线配置为新 `draft`，版本号后缀 `-copy` 或保持不变由运营修改。

### 2.6 删除版本配置

```txt
DELETE /admin-api/version/config/{ids}
```

仅 `draft` 可删。

---

## 三、权限码

| 权限码 | 说明 |
|---|---|
| `version:merchant:list` | 商户配置查询 |
| `version:merchant:query` | 商户配置详情 |
| `version:merchant:add` | 新增商户配置 |
| `version:merchant:edit` | 修改商户配置 |
| `version:merchant:remove` | 删除商户配置 |
| `version:config:list` | 版本配置查询 |
| `version:config:query` | 版本配置详情 |
| `version:config:add` | 新增 / 复制 |
| `version:config:edit` | 修改 |
| `version:config:publish` | 发布 |
| `version:config:remove` | 删除草稿 |
