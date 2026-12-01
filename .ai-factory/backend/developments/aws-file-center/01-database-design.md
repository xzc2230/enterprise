---
feature_id: FEATURE-aws-file-center
status: approved
---

# MySQL 8 数据字典与约束

十二张业务表。标识和字节数用 BIGINT，价格和金额 DECIMAL(20,8)，时刻 UTC。业务实体保留 created_at、updated_at 与操作者。外键禁止级联删除引用、流水和冻结账单。表内 id 为主键，关系表以组合键标识。

| 表 | 业务字段 | 唯一约束与索引 |
|---|---|---|
| tb_aws_storage_config | id, name, first_bound_at, config_version, membership_version, route_version, verified_account_id, provider=AWS_S3, region, bucket, endpoint, access_key_ciphertext, secret_key_ciphertext, kms_key_id, path_style_access, status, last_test_time, last_test_result, probe_cleanup, probe_progress, read_probe_progress | PK(id)；状态 ENABLED/DISABLED。内部 JSON 保存精确键清理记录、轮换/绑定能力进度和按操作者隔离的只读测试游标。 |
| tb_storage_project | id, merchant_no, project_code, project_name, storage_config_id, root_prefix, currency, status, legacy_default | UNIQUE(merchant_no,project_code)；对 legacy_default=true 生成 merchant_no，否则 NULL，唯一索引保证每商户至多一个兼容项目。配置外键；状态 ENABLED/DISABLED。 |
| tb_file_folder | id, project_id, parent_id, folder_name, path_cache, depth, status, recycled_at, purge_after, recycle_batch_id | UNIQUE(project_id,active_parent,active_name)，存活行生成父 ID（根使用保留值 0）及名称；单独对根生成 project_id 唯一索引。索引(project_id,parent_id,status)。 |
| tb_file_publication_location | file_id, storage_config_id, operation_hash, purpose, owner_task_id, owner_generation, physical_key, physical_etag, physical_version, read_key, read_etag, read_version, source_storage_config_id, write_nonce, response_recorded_at, response_generation, object_modified_at, status | 写入前登记每代随机键和唯一 nonce。S3 写回执独立提交，保存原代次、版本和 ETag，随后 HEAD 验证修改时间及元数据。PLANNED 可由现任 worker 继续验收，READY 已安装。REVIEW 保留代次不明的对象。RETIRED 持续复扫过期代次。迟到回执将 REVIEW、CLEANED 或 RETIRED 重新设为到期可扫描。 |
| tb_file_migration_version | task_id, claim_version, file_id, source_version, target_physical_key, target_physical_version, target_physical_etag, target_read_key, target_version, target_etag, stage_nonce, read_nonce, invalidated_at | 普通桶通过外键 stage_nonce、read_nonce 分别引用暂存和下载副本回执。启用版本控制时，已查验的下载别名按同一物理键和固定 S3 versionId 绑定。验证与切换各自在事务内核对回执状态、任务代次和对象身份。固定版本的下载别名在 HEAD 前按任务代次与 nonce 登记。HEAD 确认对象缺失或身份不符时，同一事务隔离回执、记录映射失效时间并撤销任务验证。历史双 nonce 为空的映射按任务、文件、目标配置及精确的物理键、下载键、版本和 ETag 匹配。物理清理按位置记录的 cleanup_scope 执行。REFERENCE 保留供审计，WRITE_TARGET 只处理本系统发起写入的目标，FILE_CONTENT 处理原始文件及其发布位置。切换事务在文件上保存 cleanup_via_migration_receipts，后续 INSTALLED 记录只引用迁移地址。每条有清理权限的位置固定 cleanup_route_generation，指向 tb_file_cleanup_route 中按配置和路由代次保存的目标与密文凭据。位置外键固定快照的完整摘要，包括密文凭据。清理优先使用原始凭据。原凭据收到认证或授权拒绝时，系统可按该行的 cleanup_replacement_generation 和 cleanup_replacement_digest 取出通过同账号、同目标和历史目录核验的替代凭据。V1.2.17 通过 cleanup_replacement_verified_at 外键关联 tb_file_cleanup_grant_verification，该表保留核验时间、操作者、目录所属项目及绑定代次。安装前重新锁定历史项目和操作者的授权行。旧替代快照保留供审计，完成项目权限及清理能力核验后可启用。普通轮换保留原始凭据及此前核验的替代快照。未绑定配置存在待清理位置时，轮换自动验证历史目录，地址保持锁定。升级时无法从旧回执证明目标身份的位置进入 REVIEW。单条或批量退休在同一事务内将未安装的 READY 写入置为 RETIRED，并设置可立即执行的清理时间。已签收副本确认清除后进入 CLEANED 并清空调度时间。已发出且尚未获写回执的副本继续观察迟到写入。STAGE 行的 physical_key 属于 source_storage_config_id，read_key 属于 storage_config_id。工作者验证对应的文件、迁移代次、源对象身份及目标签收版本后才可切换。 |
| tb_file_object | id, project_id, folder_id, storage_config_id, display_name, object_key, origin, external_url, content_type, extension, size_bytes, etag, object_version_id, published_object_key, physical_object_key, physical_etag, physical_version, md5, sha256, status, recycled_at, purge_after, recycle_batch_id | UNIQUE(storage_config_id,object_key)；同目录 UNIQUE(project_id,folder_id,active_name)。索引(project_id,folder_id,status) 与 (status,purge_after,id)。新直传文件的 sha256 为初始化时固化的 64 位小写十六进制，ACTIVE 使用方仅接受已核验的 AVAILABLE 行。`object_version_id` 保存确认响应证明的版本。下载和 HEAD 按该版本或已保存的只写一次发布键定位。迁移对每个保留的 S3 实体记录目标 ETag 与桶版本状态，已启用版本控制的目标须记录非空版本。普通目标桶在切换前生成、核验独立发布键。切换事务同时安装物理键、发布键及各自的 ETag 和版本。物理删除的历史行无须复制。外部历史记录用 EXTERNAL 标志、外部 URL 和空对象键。 |
| tb_file_operation_task | id, merchant_no, project_id, task_type, operation, subject_id, business_id, key_hash, payload_hash, payload, target_route_version, status, attempts, next_retry_at, lease_until, error_summary, result, occurred_at | UNIQUE(subject_id,project_id,operation,key_hash)；索引(status,next_retry_at,id)。payload 保存 uploadId、分片、初始 sha256、预期大小、不可变对象键/版本、校验作业 ID 与确认结果或目标信息，不存签名地址或密钥。上传事件按会话/分片/尝试标识唯一。complete 重放按原四元组、uploadId 与 payload_hash 读取同一确认任务；结果持久保存文件 ID、UPLOADING/AVAILABLE/FAILED 及脱敏错误码，终态与文件状态在同一事务写入。 |
| tb_version_release | id, release_no, project_id, merchant_no, platform, channel, release_type, version, min_version, force_update, redirect_to_store, title, content, status, publish_time | UNIQUE(release_no)，UNIQUE(project_id,platform,channel,release_type,published_slot)，发布时生成 1，其余 NULL；索引(project_id,platform,channel,release_type,status)。 |
| tb_version_release_file | release_id, file_id, file_role, sort_order, required_flag | PK(release_id,file_id,file_role)，反查索引(file_id,release_id)。两端外键，事务内强制同项目；角色 PACKAGE / MANIFEST / RESOURCE / ATTACHMENT。 |
| tb_legacy_release_import | config_id, release_id, source_md5, source_size | 以旧配置 ID 为主键，release_id 唯一且引用已导入发布单。迁移重跑跳过已登记的源行。保留历史摘要与大小原值，供原文件无法表示这些旧字段时兼容读取。 |
| tb_version_release_audit | id, project_id, release_id, replacement_release_id, action, prior_status, new_status, actor, occurred_at | 按项目和发布单外键保存每次发布、下线、替换时自动下线的状态转换，同一事务内追加记录。自动下线的记录同时关联替换它的新发布单。 |
| tb_download_record | id, request_id, token_id, merchant_no, project_id, release_id, file_id, size_bytes, client_ip_hash, user_agent_hash, status, redirect_time, request_date | UNIQUE(request_id)，索引(project_id,request_date,status)。成功签发状态 REDIRECTED，token_id 仅为随机标识或其哈希。 |
| tb_usage_daily | id, project_id, usage_date, usage_type, raw_quantity, quantity, unit, currency, price_rule_id, unit_size_snapshot, unit_price_snapshot, snapshot_time | UNIQUE(project_id,usage_date,usage_type)，索引(usage_date,project_id)。类型 STORAGE_GB_DAY、UPLOAD_REQUEST、DOWNLOAD_REQUEST、DOWNLOAD_GB。 |
| tb_billing_price_rule | id, region, item, currency, effective_from, effective_to, unit_size, unit_price | UNIQUE(region,item,currency,effective_from)；同维度写入串行化，验证半开区间不重叠，unit_size>0、unit_price>=0。 |
| tb_project_bill | id, project_id, period_type, period_start, period_end, currency, status, total_amount, frozen_at | UNIQUE(project_id,period_type,period_start,period_end)，索引(period_start,period_end,status)。DAY、MONTH 使用左闭右开 UTC 日期区间。 |
| tb_project_bill_detail | id, bill_id, currency, item, raw_quantity, unit, unit_size, unit_price, amount, price_rule_id, entry_kind, adjustment_key, line_no, source_detail_id, adjustment_reason | 原始明细以生成列 base_slot（原始行 1，调整行 NULL）建立 UNIQUE(bill_id,item,price_rule_id,base_slot)。调整单按 adjustment_key 分组并以 UNIQUE(adjustment_key,line_no) 去重；关联原明细，记录理由、操作者、时间，保持冻结账单和原明细不变。 |

配置绑定时以相同行锁设置不可清空的 first_bound_at；历史数据从项目、文件或账单来源回填。禁止修改已绑定配置的目标身份；停用时在配置锁内按 storage_config_id 检查所有项目绑定，查询不加项目状态筛选；任一绑定返回 409。迁移/合法换绑或项目按保留规则删除后解除绑定；项目启用也须锁定并检查配置。轮换验证同一 verified_account_id 和目标后用 config_version 比较更新。

成员变化同时递增 `config_version` 和 `membership_version`。绑定和轮换比较完整的 `config_version`。迁移任务在入队事务中锁定项目和两端配置，保留原 payload 中的目标版本与身份指纹，并从目标行捕获 `target_route_version`。其后比较 `route_version`（`config_version - membership_version`）及目标指纹。同一目标的多个已排队迁移可依次切换。普通绑定或换绑在相同锁内拒绝涉及迁移固定配置的变更。

任务的非空 subject_id 存储 user:<userId> 或 service:<作业名>，operation 是稳定操作名，key_hash 是幂等键 SHA-256，payload_hash 含目标资源与规范化请求。对目录/文件 (project_id,recycle_batch_id,status) 建索引，recycle_batch_id 外键指向新增状态前同事务创建的 RECYCLE 任务。该任务记录根 ID/类型和恢复结果；保留成员记录或审计快照直至重试期结束。独立回收文件同样分配批次，先前批次永不被父目录回收覆盖。文件行保留最近的 recycle_batch_id，下一次回收才替换。单文件恢复先行锁读取当前批次，与请求的 recycleBatchId 不同即 409；相同时仅允许以同一 project_id、id、状态 RECYCLED、recycle_batch_id 为条件更新，原子保存恢复结果。已恢复且批次仍匹配时可复用结果，不能先读取旧批次成功记录。

使用同表 CURRENCY_CHANGE 任务保留项目初始币种及后续生效历史（业务键为项目+UTC 月首，独立唯一，可用条件生成列）。项目行锁下登记下个未开始月份，任何已建账期覆盖该月时拒绝；项目当前 currency 只在生效时切换。聚合按历史生效区间而非当前项目列取币种。每条 tb_usage_daily 存币种与价格规则、单位、价格快照；每个 tb_project_bill 存币种，tb_project_bill_detail 保存对应日规则与价格快照。换币对任意已建账期没有 UPDATE。

文件和目录的 active_name 只在占名状态取名称，否则 NULL，利用 MySQL 唯一索引允许多个 NULL 的语义。文件占名 UPLOADING、AVAILABLE；对账置 FAILED 的既有文件也保留名称，失败上传终止后释放名称（区分任务结果）。目录占名 ACTIVE。外键或事务锁确保 folder.parent、file.folder 和 release_file 不跨项目。目录根禁止业务修改。

| 状态对象 | 允许的迁移与条件 |
|---|---|
| 文件 | UPLOADING → AVAILABLE 或 FAILED；AVAILABLE → FAILED（对账缺失）或 RECYCLED；RECYCLED → AVAILABLE（恢复）或 DELETING（期限到且零引用）；DELETING → DELETED（确认删除）。DELETING 遇错误保持原状态。 |
| 目录 | ACTIVE → RECYCLED → ACTIVE 或 DELETED；按子树原回收批次恢复，检查父目录与冲突。清空可清理后代后才清理目录。 |
| 发布单 | DRAFT → PUBLISHED → OFFLINE；复制产生新 DRAFT。草稿可编辑；OFFLINE 仅允许移除已有文件引用，保留原角色、文件及操作者的审计记录。 |
| 任务 | PENDING → RUNNING → SUCCEEDED；可重试失败转 RETRY，租约失效或到期可再次领取；第 10 次失败转 ALERT，人工核查后可重新入队。 |
| 账单 | OPEN → CALCULATED → FROZEN；重算只覆盖未冻结明细，冻结月账单不可逆。独立调整记录不覆盖冻结金额。 |

V1.2.19 为历史清理授权保留经验证的 V2 精确目录集合。升级只标记已有、非空且每项都明确为精确目录的授权。原有位置登记仍需匹配目标配置、代次、摘要和验证时间。含项目根探针的旧授权须重新验证，新安装使用 V3。

Batch 作业回执按文件、存储配置及校验 nonce 固定 STS 验证的 IAM 用户 ARN。正在运行的旧作业可用相同文件重新提交至新回执命名空间。缺少 PUT 回执的版本化探针在 `tb_storage_probe_review` 留下候选版本和路由证据，结束该次资格验证。

沿用 tb_version_merchant、tb_version_config，旧配置行和外部 URL 保留供迁移复核；若依身份使用 sys_user、sys_role、sys_user_role、sys_role_permission。权限作用域必须有可信服务端授权映射，角色功能权限本身不授予所有商户。

V1.3.0 在同一事务记录每个导入源 ID 与发布 ID。V1.3.2 从这些已提交回执固化精确集合及完成凭据，空集合也有一条完成记录。升级期间已在 deprecated 管理接口新增的配置保留在旧表。运维重跑 Flyway migrate 或执行 `CALL replay_legacy_release_import()` 复核原批次，返回首次导入数；已下线发布保持下线。历史 V1.3.0 文件保留原 checksum，新来源无法创建带导入标识的发布或追加回执。

旧管理接口可服务尚未创建项目的商户。仅 `legacy.config.evict` 和 `legacy.merchant.evict` 的 CACHE_EVICT 任务允许 project_id 为空。旧配置修改、发布和商户变更与清理任务同事务提交。提交后的 Redis 故障保留成功响应，重试沿用任务的退避、脱敏错误和第十次 ALERT。
