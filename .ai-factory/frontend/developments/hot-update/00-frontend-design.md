---
feature_id: FEATURE-hot-update
status: approved
ai_status: approved
figma_file_key: ""
figma_node_ids: []
owner: TODO
created_at: 2026-06-08
updated_at: 2026-06-08
---

# 热更新管理后台 — 前端设计

平台：**Admin（RuoYi-Vue3）**

## 1. 菜单结构

| 一级菜单 | 二级菜单 | 路由 | 权限 |
|---|---|---|---|
| 版本管理 | 商户接口配置 | `/version/merchant` | `version:merchant:list` |
| 版本管理 | 版本号管理 | `/version/config` | `version:config:list` |

## 2. 页面清单

| 页面 | 路由 | Vue 文件 | 说明 |
|---|---|---|---|
| 商户接口配置 | `/version/merchant` | `views/version/merchant/index.vue` | 按商户号维护 API 基址与版本检查路径 |
| 版本号管理 | `/version/config` | `views/version/config/index.vue` | 整包 / 热更版本 CRUD、发布 |
| 版本配置表单 | — | `views/version/config/components/ConfigForm.vue` | 新增/编辑抽屉，按 configType 动态字段 |

## 3. 商户接口配置页

### 3.1 筛选区

| 字段 | 组件 | 说明 |
|---|---|---|
| 商户号 | `el-input` | 模糊搜索 |
| 状态 | `el-select` | 全部 / 启用 / 停用 |

### 3.2 列表列

| 列 | 字段 | 说明 |
|---|---|---|
| 商户号 | `merchantNo` | |
| 接口路径 | `versionApiPath` | 默认 `/api/v1/version` |
| API 基址 | `apiBaseUrl` | |
| 完整地址 | `fullApiUrl` | 只读，基址+路径 |
| 状态 | `status` | 开关或 tag |
| 更新时间 | `updateTime` | |
| 操作 | — | 编辑、删除 |

### 3.3 表单字段

| 字段 | 校验 |
|---|---|
| merchantNo | 必填，唯一 |
| versionApiPath | 必填，以 `/` 开头 |
| apiBaseUrl | 可选，URL 格式 |
| status | 启用/停用 |
| remark | 可选 |

## 4. 版本号管理页

### 4.1 筛选区

| 字段 | 说明 |
|---|---|
| 商户号 | 下拉或输入，与商户表联动 |
| 平台 | android / ios |
| 渠道 | official / huawei 等 |
| 类型 | 整包 package / 热更 hot |
| 状态 | draft / published / offline |

### 4.2 列表列

| 列 | 说明 |
|---|---|
| 商户号 | |
| 平台 / 渠道 | |
| 类型 | tag：整包 / 热更 |
| 版本号 | `version` |
| 最低版本 | 仅整包显示 `minVersion` |
| 强制更新 | forceUpdate |
| 下载/清单地址 | downloadUrl 或 manifestUrl 省略显示 |
| 状态 | draft 灰 / published 绿 / offline 橙 |
| 发布时间 | |
| 操作 | 编辑、发布（draft）、复制、删除（draft） |

### 4.3 表单 — 整包（package）

| 字段 | 组件 | 必填 |
|---|---|---|
| merchantNo | select | 是 |
| platform | select | 是 |
| channel | select | 是 |
| version | input | 是，语义化版本 |
| minVersion | input | 是 |
| forceUpdate | switch | 否 |
| downloadUrl | input | 是 |
| fileMd5 | input | 否 |
| fileSize | input-number | 否 |
| title | input | 否 |
| content | textarea | 否 |
| redirectToStore | switch | 否 |

### 4.4 表单 — 热更（hot）

| 字段 | 组件 | 必填 |
|---|---|---|
| merchantNo / platform / channel | 同上 | 是 |
| version | input | 是 |
| forceUpdate | switch | 否 |
| manifestUrl | input | 是 |
| fileSize | input-number | 否 |
| title / content | | 否 |

### 4.5 交互

| 场景 | 处理 |
|---|---|
| 发布 | `ElMessageBox.confirm` 二次确认，调用 publish API |
| 复制 | 成功后打开编辑抽屉，status=draft |
| 已发布编辑 | 提示「改版本请复制后升版再发布」；仅允许改 title/content |
| loading | 表格 `v-loading` |
| empty | `el-empty` |
| error | `ElMessage.error` 展示 msg |

## 5. API 对接

| API | 页面 | 调用时机 |
|---|---|---|
| `GET /admin-api/version/merchant/list` | 商户页 | 进入、搜索、分页 |
| `POST/PUT/DELETE .../merchant` | 商户页 | 增删改 |
| `GET /admin-api/version/config/list` | 版本页 | 进入、筛选 |
| `POST/PUT .../config` | 版本页 | 保存草稿 |
| `PUT .../config/{id}/publish` | 版本页 | 发布 |
| `POST .../config/{id}/copy` | 版本页 | 复制 |
| `DELETE .../config/{ids}` | 版本页 | 删草稿 |

API 模块：`src/api/version/merchant.ts`、`src/api/version/config.ts`

## 6. 权限指令

```vue
v-hasPermi="['version:config:publish']"
```

## 7. 多语言（i18n key 示例）

| key | 中文 |
|---|---|
| `version.menu.title` | 版本管理 |
| `version.merchant.title` | 商户接口配置 |
| `version.config.title` | 版本号管理 |
| `version.config.type.package` | 整包更新 |
| `version.config.type.hot` | 热更新 |
| `version.config.publishConfirm` | 确认发布？同渠道已发布版本将自动下线 |

## 8. 验收标准

- [ ] 可按商户号配置接口基址与路径，列表展示完整 URL
- [ ] 可按商户号 + 平台 + 渠道管理整包与热更版本号
- [ ] 发布 / 复制 / 删除草稿流程可用
- [ ] 权限码与 RuoYi 菜单一致
- [ ] `npm run build` 通过
