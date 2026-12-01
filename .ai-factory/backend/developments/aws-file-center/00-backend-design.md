---
feature_id: FEATURE-aws-file-center
status: approved
---

# 服务边界与事务

| 服务 | 一致性边界与恢复 |
|---|---|
| Auth、StorageConfig | 登录签发 30 分钟 JWT，服务端解析身份、角色权限和授权范围。密钥经环境提供的 32 字节主密钥 AES-256-GCM 加密，每次随机 IV，密文封装 version.iv.ciphertext.tag；非本地缺密钥拒绝启动。详情仅返回 credentialsConfigured。连接测试持久化脱敏结果。已绑定项目拒绝删除配置。配置绑定、启用项目、停用与编辑共用配置行锁；只要存在绑定项目（ENABLED、DISABLED 均计入），停用即返回 409。先完成迁移/合法换绑或按保留规则删除项目、解除全部绑定，才可停用配置。一旦存在过项目、文件或账单绑定，禁止普通编辑改变目标身份（provider、已验证 AWS account ID、region、bucket、规范化 endpoint、path_style_access）。改目标须显式创建新配置及 STORAGE_MIGRATE 任务，校验后事务切换；旧配置与历史账单保留。显示名可改。轮换同账号凭证须成对提交，先验证账号、同一目标及所需读写权限，再以配置版本比较原子替换；测试失败保持旧凭证。不得借 KMS 变更改变对象目标或破坏旧对象解密。审计操作者、配置版本、非秘密变更和验证结果。 |
| Project | 校验商户范围、可用配置；在单事务内创建项目与唯一根目录。已有文件或账单时更换配置走异步迁移；迁移验证完成前维持原绑定。按真实项目关联查询商户，禁止信任请求中的 merchantNo 作为授权。 |
| FileManager | 锁项目行序列化树变更，沿 parent_id 检查环并修复后代缓存。移动/重命名只改元数据。目录回收事务先检查整棵子树有效发布引用，任一冲突整体回滚；同一事务创建 RECYCLE 任务，以其 ID 作为 recycle_batch_id，仅给本次由活动转回收的成员赋值；跳过早先已回收的成员及其子树。恢复按指定批次、根和仍处 RECYCLED 的成员，锁项目并一次检查所有到期、父节点和名称冲突后整批恢复，任何冲突整体回滚。成功批次保留结果，同一批次重试复用；根已进入更新批次则拒绝陈旧请求。单文件恢复必须提交 recycleBatchId，在项目与文件锁内先比较当前/最近批次，再执行条件状态转换。旧批次重放遇后续回收返回 409，不能命中旧成功记录绕过检查。跨项目移动拒绝；复制检查源读、目标写和目标配置，入队后返回任务 ID。 |
| Upload | 校验大小、MIME、扩展名、授权与重名。在事务中保留 UPLOADING 行、操作任务和服务端生成的不可变键 merchant/{merchantNo}/project/{projectCode}/objects/{yyyy}/{MM}/{uuid}。浏览器按限定 uploadId、编号和过期时间直传 S3；初始化和完成都校验必填 sha256（原始全文件逐字节 SHA-256，小写 64 位十六进制）；服务端在 SigV4 签名的 CreateMultipartUpload 中固定 x-amz-meta-sha256。完成先比对两次摘要、签发分片和 ETag，再用同一不可变键/版本的 HEAD 确认 ContentLength 与签名元数据。还须校验 S3 计算的 FULL_OBJECT SHA256（Base64 解码后比较）；原生 Multipart 的 SHA256 为 COMPOSITE，不可代替。仅复合校验可用时以 UPLOAD_CONFIRM 发起 S3 Batch Operations Compute checksum（SHA256、FULL_OBJECT），核对报告所属对象及版本。complete 的首次请求与每次重放只要求 aws:file:upload，须重验身份、项目、该 uploadId 会话归属，以及同一四元组及请求体。等待返回 202 UPLOADING，成功事务提交后返回 200 AVAILABLE；最终校验失败原子保存 FAILED 和 UPLOAD_FAILED，重放返回 422 统一错误体。重放读取持久确认结果，不重复执行 CompleteMultipartUpload、启动作业或计量。普通桶完成校验后，S3 在项目的 .file-center/published 前缀创建按原键与 SHA-256 定址的发布副本。复制以源 ETag 做条件、以目标不存在做前置条件，超过 5 GiB 由 S3 分段复制。首次访问历史普通桶对象先提交定位意图，再于同一项目和文件锁内安装发布键、版本和 ETag；后台可从已创建副本恢复丢失的数据库回执。下载、迁移与物理清理共享这些持久定位。分段复制逐步检查所属代次并续租，每个 worker 只操作自己创建的 MPU。遇到 NoSuchUpload 时先读取该代次发布地址以恢复完成回执。文件仅在发布键和 ETag 持久化后对浏览器可见。该前缀只授予服务受控写入，下载签名可由普通浏览器直接执行。Spring Boot 全程不传输文件正文。Multipart ETag 不作为整文件 MD5。中断由确认/孤儿任务补偿；取消中止会话并释放占名。 |
| Release | DRAFT 编辑时只选择同项目 AVAILABLE 文件；package 必须有一个主 PACKAGE，hot 必须有一个主 MANIFEST。RESOURCE、ATTACHMENT 可多条，同角色同文件不得重复。发布、下线、回收锁定同一项目行并重验文件和引用，在同一事务下线旧版本、发布新版本、写缓存清除任务；提交后立即清缓存，成功结清任务。 |
| DownloadGateway | GET /api/aws/files/{fileId}/download 校验短期签名、随机 tokenId、项目、文件、有效期及适用的有效发布引用。先确认文件可读并生成短期 URL，再按服务端 requestId 提交唯一流水，最后响应 302；失败不返回跳转。每次独立请求独立计量，数据库重复投递只记一次。 |
| Metering、Billing | 以 UTC 日界记录当日固定时点快照；持久保存快照的原始字节数，重算沿用该日快照。上传完成、分片、失败请求使用持久操作事件和唯一事件键，浏览器上报可重复去重，属于平台可观测请求。下载按成功签发流水。以项目和账期锁保护明细替换和状态更新；每项目独立事务，冻结与重算互斥。 |
| Reconciliation | S3 调用在数据库事务外进行，使用持久任务和幂等对象键。S3 完成且确认结果丢失时按同一 UPLOAD_CONFIRM 校验流程复核对象版本、大小、签名元数据及整对象 SHA-256，全部通过才补登记。源对象缺失标记 FAILED 并阻止发布；回收任务先锁项目重查全部引用和到期时间，改 DELETING 后删除；S3 确认不存在才完成 DELETED。 |

幂等请求用通过身份验证的 subjectId（user:<不可变用户主键>，调度使用 service:<固定作业名>）、授权项目、稳定 operation 和 Idempotency-Key 查找持久任务；键按原值的 SHA-256 存储。跨项目复制以源项目归组并将目标加入载荷摘要。每次重放均重新授权，四元组相同但规范化载荷摘要不同返回 409。批量校验待完成期间，幂等响应指向同一确认任务，重试或查询返回该任务当前结果，不发起新批次。

项目行锁保护换币计划与创建账期。变更请求只允许下一个尚未开始的 UTC 自然月首，任何 OPEN、CALCULATED 或 FROZEN 账期已覆盖该日/月则拒绝 409。用持久币种生效历史按用量日期选取币种；每日日用量固化币种与匹配规则 ID、计价单位和单价，日账单及明细复制该快照。月账单汇总同币种日明细。当前月、历史和已建未来账期不会被换币请求改写；历史重算沿用快照。

S3 Multipart 的整对象校验与异步计算依据 AWS 文档。[上传校验类型](https://docs.aws.amazon.com/AmazonS3/latest/userguide/checking-object-integrity-upload.html) · [静态对象校验](https://docs.aws.amazon.com/AmazonS3/latest/userguide/checking-object-integrity-at-rest.html)

## 存储配置验证与恢复

项目探针使用真实对象键格式 `{root_prefix}/objects/{yyyy}/{MM}/{uuid}`。预检确认随机键未被占用后才写入，探针不登记为业务文件。仅对探针专用目录授予的 IAM 权限无法通过项目对象能力验证。没有项目也没有待绑定根时才使用配置级专用前缀。

普通连接测试的 `REACHABLE_READ_ONLY` 表示 HeadBucket、STS 身份和根前缀版本枚举成功。轮换和首次绑定还会写入一个字节，使用普通当前键 HEAD 检查长度、校验和及 PUT 返回的版本或 ETag，再清理精确键的所有版本和删除标记。首次绑定由项目服务先授权并生成根前缀，调用 `verifyForBinding` 取得配置版本，再在绑定事务内复核授权和状态，以该版本调用 `insertVerified` 或带目标版本的 `rebindEmpty`。实际绑定、换绑和迁移切换在同一事务推进涉及配置的版本。

轮换按项目 ID 分页，每页最多 32 个根。每次请求的 AWS 调用共享 45 秒预算，每次调用最多 6 秒。配置行的内部 `probe_cleanup` 在每次 PUT 前持久化配置版本、目标指纹、随机数、持有者及精确键。取得、续用、接管和清理凭据均比较完整的已观察日志和配置版本。恢复先锁定并核对目标，再创建客户端。每次清理后保留 `CLEANUP_TOMBSTONE` 180 秒，覆盖 90 秒租约和调用及时间偏差。发现晚到版本或删除标记时先通过 CAS 延长整个页面的窗口并重置最终扫描游标，再发送 DELETE。超时或重启后沿用已延长的窗口。到期后必须完成最终空扫描才能结清该页。

窗口内编辑、停用、删除和新验证返回 409。原操作者使用相同请求重试以继续清理和下一页；普通连接测试可使用现有凭据执行清理并返回脱敏状态。具备完整项目范围权限的操作者可提交同一 STS 账号的替代凭据清理原日志。清理完成后仅保留账号基线，新轮换从第一个根重新验证。依赖超时或网络中断返回 503。内部 `probe_progress` 保存已核验的项目游标、账号、操作者、操作和配置版本，并用服务端 HMAC 绑定所提交的凭据或待绑定根。分页期间发生绑定变化会使旧证明失效。轮换在所有页完成且最终版本仍匹配时提交。版本枚举需要 `s3:ListBucketVersions`。[AWS 版本枚举](https://docs.aws.amazon.com/AmazonS3/latest/API/API_ListObjectVersions.html) · [AWS 版本删除](https://docs.aws.amazon.com/AmazonS3/latest/API/API_DeleteObject.html)

普通连接测试在 HeadBucket 和 STS 校验后，使用 `read_probe_progress` 按操作者持久化最后一个枚举成功的项目 ID。重试从该根之后继续，配置版本、目标指纹、账号或成员变化均会使原游标失效，完成后清除该操作者的游标。

自定义 endpoint 由运维通过 `AWS_STORAGE_ALLOWED_ENDPOINTS` 逐项配置完整 URL，默认使用 HTTPS。显式单一 local/test profile 可通过 `AWS_STORAGE_ALLOW_LOCAL_ENDPOINTS=true` 放行名单中的本地测试端点。自定义虚拟主机模式还需列出实际 bucket 子域的完整 URL。缺省 endpoint 使用 SDK 的 AWS 区域端点。

## 版本适配与估算

V1.3.1 支持将迁移创建的无凭据存储配置替换为已验证的启用配置。服务锁定项目和两个配置，确认原绑定仍是首次导入时的绑定、全部对象都是该来源的 EXTERNAL 文件，且项目没有账单或活动迁移。换绑事务同步更新这些文件的配置 ID，保留外部 URL 和发布引用。后续上传使用目标配置。

发布操作在项目锁后重新锁读草稿。发布审计、项目 release_generation 和状态转换同事务提交，PUBLISH、OFFLINE 和自动下线 AUTO_RETIRE 分别保存操作者和前后状态。项目发布代次同时覆盖 MySQL 排序规则视为相等的各个客户端拼写。缓存清理失败记录脱敏错误，以 30 秒为初始间隔指数退避，最大间隔 1 小时，累计十次进入 ALERT。

V1.3.0 迁移保留旧表及旧管理接口。已有兼容项目的商户以该项目的发布单为客户端读源，旧管理接口标记为 deprecated，之后通过旧接口修改的数据仅保存在旧表。升级后新增、尚未配置兼容项目的商户继续读取旧表；首次创建项目时自动将其指定为兼容项目。迁移优先保留已指定的兼容项目。商户仅有一个项目且项目已启用时，将其指定为兼容项目。其余旧商户获得独立的外部文件项目，绑定无 AWS 凭据的停用配置，初始币种为 USD。迁移收据记录旧行 ID；重跑保留运营人员后来进行的下线和解除引用操作。

GET /api/v1/version 仍以 X-Merchant-No 优先于 merchantNo，另需 platform、channel。任一缺失在进入控制器前由通用异常处理返回 HTTP 200 AjaxResult，精确正文为 {"code":500,"msg":"系统异常，请稍后重试"}。迁移为每个旧商户确定唯一兼容项目并持久标记；旧接口只在此项目内查找版本，其他项目不抢占其维度。历史 URL-only 文件标记 EXTERNAL，保留可信历史地址与原表，按网关校验后跳转可信外部源；新文件跳转至 S3。历史外部对象不进入 S3 扫描/删除。适配器使用原封套及旧空值行为，package.url（设计语义 downloadUrl）、hot.manifestUrl 在每次响应时生成网关地址。

存储 GB-day = 快照字节 / 1,000,000,000；估算流量 GB = 成功签发字节和 / 1,000,000,000；各计费项金额 = 用量 / 定价单位 × 有效单价。单价按 Region、币种、计费项与 UTC 计费日选取。缺价或区间重叠中止该项目出账并告警。以 BigDecimal 计算，明细按币种最小单位 HALF_UP，日总额为明细之和，月总额为对应日金额之和。导出和所有账单响应携带 estimate=true 和完整声明。

管理请求错误统一为 {code,message,requestId}。审计记录操作者、项目、业务 ID、动作和结果；日志脱敏，禁记密钥、口令、令牌、签名 URL。若依权限判断取当前 principal，服务端对所有对象联表检查所属项目。
