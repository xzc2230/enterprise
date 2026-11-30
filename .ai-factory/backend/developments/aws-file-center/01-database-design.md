---
feature_id: FEATURE-aws-file-center
status: approved
---

# MySQL 8 数据字典与约束

十二张业务表。标识和字节数用 BIGINT，价格和金额 DECIMAL(20,8)，时刻 UTC。业务实体保留 created_at、updated_at 与操作者。外键禁止级联删除引用、流水和冻结账单。表内 id 为主键，关系表以组合键标识。

| 表 | 业务字段 | 唯一约束与索引 |
|---|---|---|
| tb_aws_storage_config | id, name, provider=AWS_S3, region, bucket, endpoint, access_key_ciphertext, secret_key_ciphertext, kms_key_id, path_style_access, status, last_test_time, last_test_result | PK(id)；状态 ENABLED/DISABLED。 |
| tb_storage_project | id, merchant_no, project_code, project_name, storage_config_id, root_prefix, currency, status, legacy_default | UNIQUE(merchant_no,project_code)；对 legacy_default=true 生成 merchant_no，否则 NULL，唯一索引保证每商户至多一个兼容项目。配置外键；状态 ENABLED/DISABLED。 |
| tb_file_folder | id, project_id, parent_id, folder_name, path_cache, depth, status, recycled_at, purge_after | UNIQUE(project_id,active_parent,active_name)，存活行生成父 ID（根使用保留值 0）及名称；单独对根生成 project_id 唯一索引。索引(project_id,parent_id,status)。 |
| tb_file_object | id, project_id, folder_id, storage_config_id, display_name, object_key, origin, external_url, content_type, extension, size_bytes, etag, md5, sha256, status, recycled_at, purge_after | UNIQUE(storage_config_id,object_key)；同目录 UNIQUE(project_id,folder_id,active_name)。索引(project_id,folder_id,status) 与 (status,purge_after,id)。外部历史记录用 EXTERNAL 标志、外部 URL 和空对象键。 |
| tb_file_operation_task | id, merchant_no, project_id, task_type, business_id, request_key, payload, status, attempts, next_retry_at, lease_until, error_summary, result, occurred_at | UNIQUE(project_id,task_type,request_key)；索引(status,next_retry_at,id)。payload 保存 uploadId、分片、预期对象信息或目标信息，不存签名地址或密钥。上传事件按会话/分片/尝试标识唯一。 |
| tb_version_release | id, release_no, project_id, merchant_no, platform, channel, release_type, version, min_version, force_update, redirect_to_store, title, content, status, publish_time | UNIQUE(release_no)，UNIQUE(project_id,platform,channel,release_type,published_slot)，发布时生成 1，其余 NULL；索引(project_id,platform,channel,release_type,status)。 |
| tb_version_release_file | release_id, file_id, file_role, sort_order, required_flag | PK(release_id,file_id,file_role)，反查索引(file_id,release_id)。两端外键，事务内强制同项目；角色 PACKAGE / MANIFEST / RESOURCE / ATTACHMENT。 |
| tb_download_record | id, request_id, token_id, merchant_no, project_id, release_id, file_id, size_bytes, client_ip_hash, user_agent_hash, status, redirect_time, request_date | UNIQUE(request_id)，索引(project_id,request_date,status)。成功签发状态 REDIRECTED，token_id 仅为随机标识或其哈希。 |
| tb_usage_daily | id, project_id, usage_date, usage_type, raw_quantity, quantity, unit, snapshot_time | UNIQUE(project_id,usage_date,usage_type)，索引(usage_date,project_id)。类型 STORAGE_GB_DAY、UPLOAD_REQUEST、DOWNLOAD_REQUEST、DOWNLOAD_GB。 |
| tb_billing_price_rule | id, region, item, currency, effective_from, effective_to, unit_size, unit_price | UNIQUE(region,item,currency,effective_from)；同维度写入串行化，验证半开区间不重叠，unit_size>0、unit_price>=0。 |
| tb_project_bill | id, project_id, period_type, period_start, period_end, currency, status, total_amount, frozen_at | UNIQUE(project_id,period_type,period_start,period_end)，索引(period_start,period_end,status)。DAY、MONTH 使用左闭右开 UTC 日期区间。 |
| tb_project_bill_detail | id, bill_id, item, raw_quantity, unit, unit_size, unit_price, amount, price_rule_id, entry_kind, adjustment_key, line_no, source_detail_id, adjustment_reason | 原始明细以生成列 base_slot（原始行 1，调整行 NULL）建立 UNIQUE(bill_id,item,price_rule_id,base_slot)。调整单按 adjustment_key 分组并以 UNIQUE(adjustment_key,line_no) 去重；关联原明细，记录理由、操作者、时间，保持冻结账单和原明细不变。 |

文件和目录的 active_name 只在占名状态取名称，否则 NULL，利用 MySQL 唯一索引允许多个 NULL 的语义。文件占名 UPLOADING、AVAILABLE；对账置 FAILED 的既有文件也保留名称，失败上传终止后释放名称（区分任务结果）。目录占名 ACTIVE。外键或事务锁确保 folder.parent、file.folder 和 release_file 不跨项目。目录根禁止业务修改。

| 状态对象 | 允许的迁移与条件 |
|---|---|
| 文件 | UPLOADING → AVAILABLE 或 FAILED；AVAILABLE → FAILED（对账缺失）或 RECYCLED；RECYCLED → AVAILABLE（恢复）或 DELETING（期限到且零引用）；DELETING → DELETED（确认删除）。DELETING 遇错误保持原状态。 |
| 目录 | ACTIVE → RECYCLED → ACTIVE 或 DELETED；按子树原回收批次恢复，检查父目录与冲突。清空可清理后代后才清理目录。 |
| 发布单 | DRAFT → PUBLISHED → OFFLINE；复制产生新 DRAFT。草稿可编辑；OFFLINE 仅允许移除已有文件引用，保留原角色、文件及操作者的审计记录。 |
| 任务 | PENDING → RUNNING → SUCCEEDED；可重试失败转 RETRY，租约失效或到期可再次领取；第 10 次失败转 ALERT，人工核查后可重新入队。 |
| 账单 | OPEN → CALCULATED → FROZEN；重算只覆盖未冻结明细，冻结月账单不可逆。独立调整记录不覆盖冻结金额。 |

沿用 tb_version_merchant、tb_version_config，旧配置行和外部 URL 保留供迁移复核；若依身份使用 sys_user、sys_role、sys_user_role、sys_role_permission。权限作用域必须有可信服务端授权映射，角色功能权限本身不授予所有商户。
