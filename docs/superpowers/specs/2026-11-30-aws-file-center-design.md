# AWS 企业文件中心与项目账单设计方案

## 1. 文档状态

- 设计日期：2026-11-30
- 状态：用户已确认
- 适用项目：version-platform
- 实施范围：AWS S3 多存储配置、项目文件管理器、版本发布单、下载计量和项目估算账单

## 2. 目标

在现有热更新/强制更新平台中增加企业文件中心：一个商户可以拥有多个项目，每个项目绑定一个 AWS S3 存储配置，并通过多级目录管理文件。版本更新由“版本发布单”驱动，发布单可以引用多个文件，同一文件也可以被多个发布单复用。

平台按项目统计存储量、下载流量和请求次数，依据后台维护的单价生成日账单和月账单。现有客户端版本检查接口路径和响应结构保持不变。

## 3. 已确认决策

1. 一个商户包含多个项目。
2. 支持多个 AWS 账号、Region 和 Bucket，每个项目绑定一个存储配置。
3. 文件管理器采用数据库元数据驱动的虚拟目录模型。
4. 文件管理器采用“项目树 + 文件列表 + 文件详情”的三栏布局。
5. 文件可以被多个版本发布单引用。
6. 下载使用平台网关计量，再通过 HTTP 302 跳转到 S3 预签名地址。
7. 费用使用项目级估算账单，不接入 AWS Cost Explorer 官方分摊。
8. 删除进入回收站，默认保留 30 天；发布引用未解除前禁止物理删除。
9. 所有新增接口统一使用 `/api/aws/**`。
10. 现有 `GET /api/v1/version` 路径、请求参数和响应结构保持不变。

## 4. 方案选择

### 4.1 采用方案

采用“数据库元数据 + S3 不可变对象 + 下载网关”的企业文件中心方案。

数据库保存商户、项目、虚拟目录、文件元数据、发布关系、下载流水和账单；S3 只保存实际二进制对象。文件移动和重命名只修改数据库元数据，不复制 S3 对象。

### 4.2 未采用方案

- S3 Prefix 直管：开发量较小，但不利于实现引用保护、回收站、稳定移动和实时计量。
- 全代理存储网关：控制能力最强，但所有文件流量经过应用服务器，带宽成本和运维复杂度过高。

## 5. 总体架构

```text
Vue 3 管理后台
  ├─ AWS 存储配置
  ├─ 项目管理
  ├─ 三栏文件管理器
  ├─ 版本发布单
  └─ 项目账单
          │
          ▼
Spring Boot /api/aws/**
  ├─ StorageConfig 模块
  ├─ Project 模块
  ├─ FileManager 模块
  ├─ Release 模块
  ├─ DownloadGateway 模块
  ├─ Metering 模块
  ├─ Billing 模块
  └─ Reconciliation 模块
          │
          ├──────────► MySQL：业务状态、关系、流水、账单
          ├──────────► Redis：发布结果缓存、短期令牌、幂等控制
          └──────────► AWS S3：不可变文件对象

客户端 ──► GET /api/v1/version
                    │ 返回原有字段，URL 指向下载网关
                    ▼
          GET /api/aws/files/{fileId}/download?token=...
                    │ 记录计量流水
                    ▼
          302 S3 短期预签名地址
```

## 6. 存储与目录模型

### 6.1 S3 Object Key

```text
merchant/{merchantNo}/project/{projectCode}/objects/{yyyy}/{MM}/{uuid}
```

Object Key 不包含用户可修改的文件夹名和文件名。项目、目录、文件名及层级关系保存在数据库中，避免移动或重命名时触发 S3 CopyObject 与 DeleteObject。

### 6.2 目录规则

- `tb_file_folder.parent_id` 支持任意层级目录。
- 同一父目录下，未删除的文件夹名称必须唯一。
- 同一目录下，未删除的文件名称必须唯一。
- 不允许把目录移动到自身或子孙目录下。
- 跨项目移动不作为普通移动处理，必须执行异步复制任务。
- 项目根目录不可删除、重命名或移动。

### 6.3 文件状态

```text
UPLOADING → AVAILABLE → RECYCLED → DELETING → DELETED
                   ↘ FAILED
```

- `UPLOADING`：已创建上传会话，S3 对象尚未确认。
- `AVAILABLE`：对象存在并完成元数据校验，可以被发布单引用。
- `RECYCLED`：逻辑删除，仍可恢复。
- `DELETING`：回收期已结束，正在物理删除。
- `DELETED`：S3 对象已删除，仅保留必要审计记录。
- `FAILED`：上传、校验或对账失败，不允许发布。

## 7. 数据模型

### 7.1 AWS 存储配置 `tb_aws_storage_config`

关键字段：`id`、`name`、`provider`、`region`、`bucket`、`endpoint`、`access_key_ciphertext`、`secret_key_ciphertext`、`kms_key_id`、`path_style_access`、`status`、`last_test_time`、`last_test_result`、审计字段。

凭证使用 AES-GCM 或云 KMS 加密。查询接口只返回是否已配置凭证，不返回密文或明文。

### 7.2 项目 `tb_storage_project`

关键字段：`id`、`merchant_no`、`project_code`、`project_name`、`storage_config_id`、`root_prefix`、`currency`、`status`、审计字段。

`merchant_no + project_code` 唯一。项目产生文件或账单后，更换存储配置必须创建迁移任务，不能直接修改外键。

### 7.3 目录 `tb_file_folder`

关键字段：`id`、`project_id`、`parent_id`、`folder_name`、`path_cache`、`depth`、`status`、审计字段。

`path_cache` 用于查询和展示，不作为真实层级的唯一事实来源；父子关系以 `parent_id` 为准。

### 7.4 文件 `tb_file_object`

关键字段：`id`、`project_id`、`folder_id`、`storage_config_id`、`display_name`、`object_key`、`content_type`、`extension`、`size_bytes`、`etag`、`md5`、`sha256`、`status`、`recycled_at`、`purge_after`、审计字段。

`storage_config_id + object_key` 唯一。

### 7.5 文件操作任务 `tb_file_operation_task`

保存 Multipart 上传确认、跨项目复制、物理删除、孤儿清理和存储迁移任务。关键字段包括任务类型、业务对象、状态、重试次数、下次重试时间、请求幂等键和错误摘要。

### 7.6 版本发布单 `tb_version_release`

关键字段：`id`、`release_no`、`project_id`、`merchant_no`、`platform`、`channel`、`release_type`、`version`、`min_version`、`force_update`、`redirect_to_store`、`title`、`content`、`status`、`publish_time`、审计字段。

状态：`DRAFT → PUBLISHED → OFFLINE`。

同一项目、平台、渠道和发布类型只能存在一个有效的 `PUBLISHED` 发布单。发布服务使用数据库锁或乐观锁保证并发安全。

### 7.7 发布文件 `tb_version_release_file`

关键字段：`release_id`、`file_id`、`file_role`、`sort_order`、`required_flag`。

文件角色包括 `PACKAGE`、`MANIFEST`、`RESOURCE` 和 `ATTACHMENT`。`release_id + file_id + file_role` 唯一。

### 7.8 下载流水 `tb_download_record`

关键字段：`request_id`、`token_id`、`merchant_no`、`project_id`、`release_id`、`file_id`、`size_bytes`、`client_ip_hash`、`user_agent_hash`、`status`、`redirect_time`、`request_date`。

该表记录成功签发并跳转的估算流量，不宣称代表 S3 的真实传输完成量。

### 7.9 用量与账单

- `tb_usage_daily`：项目每日存储 GB-day、上传请求、下载请求和估算下载字节。
- `tb_billing_price_rule`：按 Region、计费项、币种维护生效时间区间和单价。
- `tb_project_bill`：项目日账单或月账单，状态为 `OPEN → CALCULATED → FROZEN`。
- `tb_project_bill_detail`：保存每个计费项的计量值、单价和金额。

项目、账期、账单类型必须唯一。冻结后的账单不可覆盖，只能创建调整单。

## 8. API 设计

### 8.1 AWS 存储配置

认证接口同样遵循统一前缀：

```text
POST /api/aws/auth/login
GET  /api/aws/auth/me
```

```text
GET    /api/aws/storage-configs
GET    /api/aws/storage-configs/{id}
POST   /api/aws/storage-configs
PUT    /api/aws/storage-configs/{id}
DELETE /api/aws/storage-configs/{id}
POST   /api/aws/storage-configs/{id}/test
POST   /api/aws/storage-configs/{id}/cleanup
```

`/test` 只检查桶、账号和版本列表读取权限，不写入或删除 S3 对象。待清理探针由 `/cleanup` 单独恢复；该操作可能删除先前写入的探针版本，需要 `s3:DeleteObjectVersion`。

### 8.2 项目

```text
GET    /api/aws/projects
GET    /api/aws/projects/{id}
POST   /api/aws/projects
PUT    /api/aws/projects/{id}
DELETE /api/aws/projects/{id}
```

### 8.3 目录与文件

```text
GET    /api/aws/folders/tree
POST   /api/aws/folders
PUT    /api/aws/folders/{id}
POST   /api/aws/folders/{id}/move
DELETE /api/aws/folders/{id}

GET    /api/aws/files
GET    /api/aws/files/{id}
POST   /api/aws/files/{id}/move
POST   /api/aws/files/{id}/copy
PUT    /api/aws/files/{id}/rename
DELETE /api/aws/files/{id}
POST   /api/aws/files/{id}/restore
GET    /api/aws/recycle-bin
```

### 8.4 Multipart 上传

```text
POST /api/aws/uploads/initiate
POST /api/aws/uploads/{uploadId}/parts/sign
POST /api/aws/uploads/{uploadId}/complete
POST /api/aws/uploads/{uploadId}/abort
```

前端直传 S3。后端只签发指定项目、Object Key、分片编号和过期时间的上传凭证，并在完成时校验对象元数据。

### 8.5 发布单

```text
GET  /api/aws/releases
GET  /api/aws/releases/{id}
POST /api/aws/releases
PUT  /api/aws/releases/{id}
POST /api/aws/releases/{id}/publish
POST /api/aws/releases/{id}/offline
POST /api/aws/releases/{id}/copy
```

### 8.6 下载网关

```text
GET /api/aws/files/{fileId}/download?token=...
```

下载令牌绑定文件、项目、发布单、过期时间和随机标识。网关校验后写入下载流水，并返回 S3 短期预签名 URL 的 302 响应。

### 8.7 账单

```text
GET  /api/aws/bills
GET  /api/aws/bills/{id}
GET  /api/aws/bills/{id}/details
POST /api/aws/bills/recalculate
POST /api/aws/bills/{id}/freeze
GET  /api/aws/bills/{id}/export

GET  /api/aws/price-rules
POST /api/aws/price-rules
PUT  /api/aws/price-rules/{id}
```

### 8.8 现有接口兼容

```text
GET /api/v1/version
```

请求参数、Header 和响应字段保持不变。`downloadUrl` 与 `manifestUrl` 仍使用原字段名，但值由直接 S3/CDN 地址改为下载网关地址。

## 9. 发布流程

1. 运营人员在项目目录上传 APK、Manifest 或资源包。
2. 上传完成后，后端校验文件状态、大小和摘要。
3. 运营人员创建草稿发布单并选择文件角色。
4. 发布前校验项目、平台、渠道、版本字段和必需文件角色。
5. 在事务中锁定发布维度，下线旧发布单并发布新发布单。
6. 事务提交后清除 Redis 中对应客户端版本缓存。
7. 客户端继续调用原版本检查接口，获得下载网关 URL。
8. 下载网关记录计量流水并跳转到 S3。

缓存清除失败时写入补偿任务，确保最终失效。

## 10. 回收站与物理删除

1. 普通删除把文件或目录标记为 `RECYCLED`，设置 `purge_after = recycled_at + 30 days`。
2. 被有效发布单引用的文件拒绝进入回收站。
3. 被历史发布单引用的文件可以进入回收站，但引用解除前不能物理删除。
4. 回收期内允许恢复，恢复时检查目标目录和同名冲突。
5. 清理任务将满足条件的文件改为 `DELETING`，删除 S3 对象后改为 `DELETED`。
6. 删除失败保留 `DELETING` 状态并指数退避重试；超过阈值后告警。

## 11. 计量与账单

### 11.1 计量项目

- 存储量：每日固定时间汇总每个项目 `AVAILABLE + RECYCLED` 文件字节数，换算 GB-day。
- 上传请求：按完成的上传、分片和失败请求汇总。
- 下载请求：按下载网关成功跳转次数汇总。
- 下载流量：按成功跳转次数乘文件大小估算。

### 11.2 费用计算

```text
存储费 = GB-day × 存储日单价
上传请求费 = 上传请求数 ÷ 单价单位 × 单价
下载请求费 = 下载请求数 ÷ 单价单位 × 单价
下载流量费 = 估算下载 GB × 流量单价
```

所有金额使用高精度十进制计算，明确币种和舍入规则。后台页面和导出文件必须标注“平台估算账单，不等同于 AWS 官方结算单”。

### 11.3 幂等性

日汇总使用 `project_id + usage_date + usage_type` 唯一键。账单使用 `project_id + period_type + period_start + period_end` 唯一键。重算只覆盖未冻结账单。

## 12. 前端设计

### 12.1 一级功能

- AWS 存储配置
- 项目管理
- 文件管理器
- 版本发布单
- 项目账单

### 12.2 文件管理器三栏布局

- 左栏：商户、项目、S3 配置入口和回收站。
- 中栏：面包屑、搜索、新建目录、上传、批量操作和文件列表。
- 右栏：文件元数据、S3 信息、发布引用、当月下载量、费用概览和操作按钮。

大文件使用 Multipart Upload，显示分片进度、暂停、继续、取消和失败重试。上传完成前文件不可用于发布。

### 12.3 发布单页面

发布单表单选择项目、平台、渠道、发布类型、版本号和文件。文件选择器只展示同项目 `AVAILABLE` 文件，并按 APK、Manifest、资源包等角色校验。

### 12.4 账单页面

提供项目、商户、账期和状态筛选；展示存储费、请求费、流量费和总金额；支持明细查看、未冻结账单重算、月账单冻结和导出。

## 13. 权限与安全

权限标识：

```text
aws:storage:list/add/edit/remove/test
aws:project:list/add/edit/remove
aws:file:list/upload/download/move/remove/restore
aws:release:list/add/edit/publish/offline
aws:bill:list/export/recalculate/freeze
aws:price:list/edit
```

- `/api/aws/**` 除登录接口和下载网关外必须通过若依 JWT 身份认证和服务端授权。
- 商户和项目权限必须在服务端校验，不能只依赖前端按钮控制。
- 下载令牌使用服务端签名，短期有效，不包含真实 Secret Key 和 Object Key。
- 上传校验扩展名、MIME、大小、项目权限和 Object Key 范围。
- Access Key 与 Secret Key 加密保存，日志和异常信息中不得输出凭证。
- 存储配置、文件删除、发布、账单重算和冻结操作记录审计日志。
- 当前项目中放行所有请求、权限恒为真的占位实现必须在本功能上线前替换。

## 14. 异常处理与最终一致性

- S3 上传成功但确认失败：任务表记录对象，定时扫描并补登记或清理孤儿对象。
- 数据库显示可用但 S3 对象不存在：对账后将文件标记为 `FAILED` 并阻止发布。
- 发布事务成功但缓存失效失败：写入补偿任务并重试缓存失效。
- 数据库已进入 `DELETING` 但 S3 删除失败：保持状态并重试，不提前标记 `DELETED`。
- 上传、复制、删除、计量和出账请求均使用幂等键，重复请求不得产生重复对象或重复费用。
- 异常响应使用统一错误码，不向调用方暴露 AWS SDK 堆栈、Bucket 内部信息或数据库错误。

## 15. 测试与验收

### 15.1 单元测试

- 目录循环移动、层级和同名校验。
- 发布文件角色校验、引用保护和状态机。
- 账单单价、单位换算、舍入、重算和冻结。
- 下载令牌签名、过期、文件和项目绑定。

### 15.2 集成测试

- 使用 LocalStack 或独立测试 Bucket 验证 Multipart 上传、预签名、复制和删除。
- 验证数据库事务、任务补偿和重试幂等性。
- 验证不同商户、项目和存储配置的数据隔离。
- 验证现有 `GET /api/v1/version` 请求和响应兼容。

### 15.3 端到端验收

1. 创建 S3 配置并测试连接。
2. 在商户下创建两个项目并绑定不同存储配置。
3. 创建三级目录并上传大文件。
4. 创建发布单并关联多个文件。
5. 发布后通过原版本接口获得下载网关 URL。
6. 下载后生成用量流水和日账单。
7. 验证已发布文件不可删除。
8. 下线和解除引用后移入回收站、恢复，再执行到期清理。
9. 验证月账单冻结后不能覆盖重算。

## 16. 分阶段实施

### 阶段一：安全与基础模型

- 补齐真实认证授权和审计。
- 建立 S3 存储配置、项目、目录和文件模型。
- 实现 Multipart 上传和三栏文件管理器。

### 阶段二：发布单与兼容适配

- 建立版本发布单和文件多对多关系。
- 迁移现有版本配置。
- 保持原版本查询接口兼容并切换下载 URL。

### 阶段三：下载网关与计量

- 实现下载令牌、302 跳转和用量流水。
- 实现存储快照、日用量汇总和异常补偿。

### 阶段四：账单与运营能力

- 实现单价规则、日/月账单、重算、冻结和导出。
- 完成回收站物理清理、孤儿对象扫描和告警。

### 阶段五：验证与发布

- 完成单元、集成、端到端和安全测试。
- 验证原更新接口兼容性和高并发读性能。
- 先选择一个商户灰度，再逐步迁移其余项目。

## 17. 非目标

- 本阶段不实现 AWS Cost Explorer 官方费用同步。
- 本阶段不实现 CloudFront/S3 访问日志校准，因此账单属于平台估算。
- 本阶段不提供跨云对象存储统一抽象，只实现 AWS S3；数据模型保留 `provider` 字段供未来扩展。
- 本阶段不让文件内容经过 Spring Boot 应用服务器传输，大文件由前端直传 S3。

## 18. AI Factory 门禁文档

正式开发前需要基于本方案生成并批准：

```text
.ai-factory/requirements/FEATURE-aws-file-center.md
.ai-factory/api/contracts/FEATURE-aws-file-center-api-design.md
.ai-factory/api/openapi/aws-file-center-api.yaml
.ai-factory/backend/developments/aws-file-center/00-backend-design.md
.ai-factory/backend/developments/aws-file-center/01-database-design.md
.ai-factory/backend/developments/aws-file-center/02-cache-kafka-design.md
.ai-factory/frontend/developments/aws-file-center/00-frontend-design.md
.ai-factory/frontend/developments/aws-file-center/02-page-structure.md
.ai-factory/frontend/developments/aws-file-center/03-component-split.md
```

以上需求、API、后端和前端设计状态全部变为 `approved` 后，才进入实现阶段。
