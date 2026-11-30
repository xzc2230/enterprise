---
feature_id: FEATURE-aws-file-center
status: approved
---

# AWS 文件中心 API 契约

OpenAPI 3.0.3 文件定义路径、操作 ID、必填参数、请求/响应模型与安全方案。管理接口需若依 JWT 和操作权限。查询身份仅需有效 JWT；下载使用必填的短期签名 query token，绑定随机标识、文件、项目、签发/到期时刻以及适用的发布单，签发源重新验证状态。登录、下载网关是 /api/aws/** 中仅有的管理 JWT 例外。所有数据使用服务端确权的商户、项目范围。

## 操作目录

| 方法与路径 | 行为 | 权限或凭证 | 幂等性 |
|---|---|---|---|
| POST /api/aws/auth/login | 验证用户名与口令并签发 JWT | 公开登录 | 服务端校验当前状态 |
| GET /api/aws/auth/me | 读取当前用户及授权范围 | 有效 JWT | 只读 |
| GET /api/aws/storage-configs | 分页查看可见存储配置 | aws:storage:list | 只读 |
| GET /api/aws/storage-configs/{id} | 读取脱敏配置 | aws:storage:list | 只读 |
| POST /api/aws/storage-configs | 保存加密配置 | aws:storage:add | 服务端校验当前状态 |
| PUT /api/aws/storage-configs/{id} | 修改配置；两项密钥须同时更新或同时省略 | aws:storage:edit | 覆盖指定值 |
| DELETE /api/aws/storage-configs/{id} | 删除未被使用的配置 | aws:storage:remove | 目标状态幂等 |
| POST /api/aws/storage-configs/{id}/test | 验证可达性并记录最近测试结果 | aws:storage:test | 服务端校验当前状态 |
| GET /api/aws/projects | 分页查询授权项目 | aws:project:list | 只读 |
| GET /api/aws/projects/{id} | 获取项目与根目录 | aws:project:list | 只读 |
| POST /api/aws/projects | 创建项目与唯一根目录 | aws:project:add | 服务端校验当前状态 |
| PUT /api/aws/projects/{id} | 更新项目信息；已使用的配置不可直接换绑 | aws:project:edit | 覆盖指定值 |
| DELETE /api/aws/projects/{id} | 删除无文件、发布和账单的空项目 | aws:project:remove | 目标状态幂等 |
| GET /api/aws/folders/tree | 按项目和可选父目录加载子节点 | aws:file:list | 只读 |
| POST /api/aws/folders | 在指定项目创建目录 | aws:file:upload | 服务端校验当前状态 |
| PUT /api/aws/folders/{id} | 重命名；restore=true 时按恢复权限恢复目录 | 按动作 aws:file:move 或 aws:file:restore | 覆盖指定值 |
| POST /api/aws/folders/{id}/move | 移动同项目目录 | aws:file:move | 服务端校验当前状态 |
| DELETE /api/aws/folders/{id} | 检查子树引用并逻辑回收 | aws:file:remove | 必传 Idempotency-Key |
| GET /api/aws/files | 按目录或发布选择条件分页查询文件 | aws:file:list | 只读 |
| GET /api/aws/files/{id} | 文件元数据、引用和按权限返回的用量、下载链接 | aws:file:list | 只读 |
| POST /api/aws/files/{id}/move | 移动同项目文件 | aws:file:move | 服务端校验当前状态 |
| POST /api/aws/files/{id}/copy | 异步复制；另需源读取和目标写入权限 | 源 aws:file:list、aws:file:move；目标 aws:file:upload | 必传 Idempotency-Key |
| PUT /api/aws/files/{id}/rename | 更新显示名称 | aws:file:move | 覆盖指定值 |
| DELETE /api/aws/files/{id} | 检查有效引用并标记回收 | aws:file:remove | 必传 Idempotency-Key |
| POST /api/aws/files/{id}/restore | 检查期限、目标和同名冲突 | aws:file:restore | 服务端校验当前状态 |
| GET /api/aws/recycle-bin | 分页列出项目回收站 | aws:file:list | 只读 |
| POST /api/aws/uploads/initiate | 初始化受限 Multipart 会话 | aws:file:upload | 必传 Idempotency-Key |
| POST /api/aws/uploads/{uploadId}/parts/sign | 签发 15 分钟有效的指定分片上传地址 | aws:file:upload | 服务端校验当前状态 |
| POST /api/aws/uploads/{uploadId}/complete | 确认 ETag、大小及摘要并返回可用文件 | aws:file:upload | 必传 Idempotency-Key |
| POST /api/aws/uploads/{uploadId}/abort | 中止 Multipart 并释放资源 | aws:file:upload | 必传 Idempotency-Key |
| GET /api/aws/releases | 分页查询项目发布单 | aws:release:list | 只读 |
| GET /api/aws/releases/{id} | 获取发布单和有序文件角色 | aws:release:list | 只读 |
| POST /api/aws/releases | 创建草稿 | aws:release:add | 服务端校验当前状态 |
| PUT /api/aws/releases/{id} | 编辑草稿；OFFLINE 仅可审计解除既有引用 | aws:release:edit | 覆盖指定值 |
| POST /api/aws/releases/{id}/publish | 在维度锁内替换当前发布单 | aws:release:publish | 服务端校验当前状态 |
| POST /api/aws/releases/{id}/offline | 下线已发布版本 | aws:release:offline | 服务端校验当前状态 |
| POST /api/aws/releases/{id}/copy | 复制为新草稿 | aws:release:add | 服务端校验当前状态 |
| GET /api/aws/files/{fileId}/download | 签名令牌授权下载，记录流水并重定向 | 签名 token | 按服务端 requestId 去重独立计量 |
| GET /api/aws/bills | 分页查询日/月估算账单 | aws:bill:list | 只读 |
| GET /api/aws/bills/{id} | 取得估算账单 | aws:bill:list | 只读 |
| GET /api/aws/bills/{id}/details | 读取用量与单价快照 | aws:bill:list | 只读 |
| POST /api/aws/bills/recalculate | 重新计算未冻结账单 | aws:bill:recalculate | 必传 Idempotency-Key |
| POST /api/aws/bills/{id}/freeze | 冻结已计算月账单 | aws:bill:freeze | 服务端校验当前状态 |
| GET /api/aws/bills/{id}/export | 导出含估算声明的 CSV | aws:bill:export | 只读 |
| GET /api/aws/price-rules | 分页获取生效单价 | aws:price:list | 只读 |
| POST /api/aws/price-rules | 新建生效区间 | aws:price:edit | 服务端校验当前状态 |
| PUT /api/aws/price-rules/{id} | 更新价格并检查区间重叠 | aws:price:edit | 覆盖指定值 |
| GET /api/v1/version | 保留原客户端查询、封套及错误码 | 原客户端公开契约 | 只读 |

## 状态及重试契约

- 配置一旦有过项目、文件或账单绑定，普通编辑更改 provider、已验证 AWS 账号、Region、Bucket、endpoint、path-style 返回 409；只要仍有项目绑定（包括 DISABLED 项目），停用返回 409。须先完成迁移/合法换绑或按保留规则删除项目并解除绑定。目标迁移先建新配置，完成显式迁移并验证后切换。显示名可直接修改；同账号同目标轮换成对凭证，测试成功才原子更新并记录脱敏审计。
- 初始化与完成均必传相同的原始全文件 sha256（64 位小写十六进制）。S3 签名元数据、HEAD 大小及 S3 计算的整对象 SHA-256 全部匹配后返回 200 AVAILABLE。只需 aws:file:upload 即可重放 complete 查询当前结果；使用同一用户、项目、操作、Idempotency-Key、uploadId 及完全相同的请求体。202 UPLOADING 表示继续重放，200 AVAILABLE 表示成功，422 UPLOAD_FAILED 表示文件已为 FAILED 的持久终态；相同重放返回同一终态，不再次上传、确认或出账。仅具备 aws:file:list 的用户也可在其授权范围内查看文件详情。Multipart ETag 用于识别分片，COMPOSITE SHA256 不能代替 FULL_OBJECT SHA256。
- 项目修改币种时 currency 与 currencyEffectiveFrom 成对提交；只允许下个未开始的 UTC 月首，目标月已有覆盖账期返回 409。当前值与 pendingCurrency 分开返回。OPEN、CALCULATED、FROZEN 和日用量的历史币种、规则与价格快照保持原值。账单 CALCULATED/FROZEN 必须返回三项 storageAmount、requestAmount、transferAmount；仅 OPEN 可缺省。
- 服务端以 subjectId（JWT 中的不可变用户 ID 映射为 user:<userId>）、授权项目、稳定 operation、Idempotency-Key 的 SHA-256 四元组去重。跨项目复制以源项目归组，目标和资源 ID 进入载荷摘要。复用键时重新授权，同范围异参返回 409。后台作业使用 service:<固定作业名>。
- 回收站返回 recycleBatchId。POST /api/aws/files/{id}/restore 必传当时观察的 recycleBatchId，缺少为 400；锁定文件后校验当前批次并条件更新。即使旧批次曾成功恢复，若文件随后被新批次回收，旧请求也返回 409，不改变当前文件或期限。恢复目录用 restore=true 和 recycleBatchId；只处理此次由活动转回收的成员。原先回收的子树维持其旧批次。已有完整响应快照时，批次重试复用原结果。新批次覆盖根后陈旧请求返回 409；任一到期、授权或命名冲突不部分恢复。

- 成功恢复后，服务端在同一事务保存首次响应。当前批次匹配且凭据含完整快照时，重放返回该次响应中的名称、目标、目录深度或文件元数据。对于升级前已成功恢复、旧凭据却缺少完整响应快照的记录，同批次重放 PUT /api/aws/folders/{id} 的目录恢复或 POST /api/aws/files/{id}/restore 的文件恢复均返回 409 CONFLICT。后续普通移动、改名不改变已保存的响应。新批次优先于旧凭据。
- 目录编辑请求的 restore 仅接受 JSON 布尔值。true 表示恢复，false 或省略表示重命名。显式 null、数字或字符串返回 400 INVALID_ARGUMENT，目录和成员状态保持原值。
- 文件和目录请求体中的 ID 和回收批次均使用正 int64 JSON 整数。字符串、小数和超出范围的数字返回 400。

## 请求与结果

文件列表项、详情以及元数据变更成功响应始终包含 contentType 和 sizeBytes。已存记录的 MIME 类型未知时返回 null。历史 EXTERNAL 文件的大小未知时返回 null；已知零字节文件返回 0。缺失的可选摘要、扩展名和回收时间字段省略。新上传初始化仍要求有效 MIME 类型和非负字节数。

管理接口发 Authorization: Bearer JWT。分页参数 page 默认 1，pageSize 默认 20、最大 200；成功 JSON 一般为 {data: ...}，分页 data 含 items 和 total。新建返回 201，异步复制返回 202 和 taskId，无响应体的成功操作为 204。上传、复制、回收、出账写入按幂等键和载荷摘要判重；同键异参返回 409；计量流水按服务端生成的 requestId 去重。直传 S3 的请求计数来自平台可见事件。每次尝试用唯一 attemptId；签发、完成或取消时由浏览器携带已观察的分片结果；同一结果重复上报只计一次，未观测量不计入估算。响应中的下载地址仅对拥有下载权限且资源状态有效的用户提供，受限费用数据仅对有账单权限的用户提供。凭证字段仅用于写入，配置读取使用 credentialsConfigured。

| HTTP | 新接口 code 示例 | 说明 |
|---|---|---|
| 400 | INVALID_ARGUMENT | 缺字段、无效分片、角色错误 |
| 401 | UNAUTHENTICATED | JWT 或下载 token 缺失、签名错误、过期 |
| 403 | FORBIDDEN | 已认证但缺权限，或下载绑定校验失败 |
| 404 | NOT_FOUND | 资源不存在或不在调用者授权项目范围 |
| 409 | CONFLICT | 根目录变更、同名、循环、发布引用、冻结或幂等冲突 |
| 422 | UPLOAD_FAILED | 完整性确认终态 FAILED，停止重放，服务端保留原确认结果 |
| 503 | DEPENDENCY_UNAVAILABLE | 临时存储或数据库不可用 |

新接口错误体示例为 `{"code":"CONFLICT","message":"文件仍被已发布版本引用","requestId":"r-49"}`。请求日志可据 requestId 关联；响应隐藏对象键、SDK 异常和数据库细节。下载成功 302 带 Location 及 Cache-Control: no-store，签发并提交成功流水后再发响应。账单列表、详情、明细、重算、冻结及导出都含 estimate=true 与“平台估算账单，不等同于 AWS 官方结算单”。

## 旧版客户端金样

GET /api/v1/version 要求 platform 和 channel，商户取非空 X-Merchant-No，缺失时取 merchantNo 查询参数。使用原 ClientApiResult 的 code、message、data，成功 code=0；缺商户返回 40000，停用商户返回 40401。无有效发布时保留原空值序列化行为。包更新使用 data.package 的 version、minVersion、force、url、md5、size、title、content、redirectToStore；热更新使用 data.hot 的 version、force、manifestUrl、size、title、content。文档中的 downloadUrl 是包下载地址的业务名称，在原 JSON 中对应 data.package.url。仅将两个地址值指向 GET /api/aws/files/{fileId}/download?token=...。针对缺参金样，GET /api/v1/version?merchantNo=M&channel=stable 和 GET /api/v1/version?merchantNo=M&platform=android 均由 Spring 参数绑定触发通用异常处理，HTTP 200，正文逐字段为 `{"code":500,"msg":"系统异常，请稍后重试"}`。

同一商户的多项目通过既有客户端对应的唯一兼容项目解析，客户端无需传项目号。

文件与文件详情的只读 objectVersionId 为发布时确认的 S3 版本。下载及签名读取绑定该版本。普通桶使用经 ETag 条件复制的只写一次发布键。浏览器直接对 302 Location 执行 GET，签名无需额外请求头。历史行首次读取时持久安装该发布定位。迁移至普通桶时，在切换前验收目标发布地址；源或目标物理上传键后续被覆盖时，已发布内容仍可读取。完成 MPU 丢失回执且无法证明原版本时，上传转为失败并生成待人工处理的 ALERT，保留候选对象及原配置、键和会话证据。移交后允许项目迁移。
