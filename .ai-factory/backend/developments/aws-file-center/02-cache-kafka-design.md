---
feature_id: FEATURE-aws-file-center
status: approved
---

# 缓存、可靠任务与定时作业

Redis 仅保存可重建状态。所有键添加 app:{env}: 前缀，维度值使用规范化编码；禁止放入 AWS 密钥或带签名的 URL。

生产切换沿用原 Compose 项目名和数据卷。部署前准备两个独立 Redis 口令、已演练的兼容回滚镜像标签与 SHA-256 ID，以及有已发布版本的健康商户、平台和渠道。`pwsh backend/scripts/cutover-version-cache.ps1 -CheckOnly` 校验凭据、镜像和当前读源中的样本。正常切换由同一脚本执行，停入口并替换 Redis，逐实例验证 `/api/v1/version` 成功响应和非空版本号，最后启动 Nginx 并从主机复验。回滚参数 `-Rollback` 恢复 version-v2 的备用凭据并检查三个容器的实际镜像 ID。两种模式都禁用 default，原 TCP 连接随替换断开。完整命令见 `docker/DEPLOYMENT.md`。

V1.3.0 升级前还会按实际迁移规则预测项目指定、既有发布保留以及旧行导入顺序，确认升级两侧的样本均可见。回滚可指定演练时的独立样本和旧表或发布读源。容器创建后保持停止状态，三个 `.Image` 全部通过核验后才按容器 ID 启动应用。

| 其余键名 | 默认过期 | 用途与失效 |
|---|---|---|
| version:v2:cfg:{merchant}:{platform}:{channel}:{stamp} | 300–360 秒；无效商户 60–90 秒 | 各维度独立按 Locale.ROOT 小写和 UTF-8 Base64url 编码。读源戳包含商户 ID、商户行微秒变更时间、有效性、兼容项目及内容代次。0 表示旧表，负项目 ID 表示停用。旧表发布行通过 ID 和数据库自动更新的微秒时间计算摘要。命中和回填使用该戳。发布、下线在事务内登记清理任务。下载 token 在响应时签发。 |
| version:v2:lock:cfg:{merchant}:{platform}:{channel} | Redisson 自动续租，最多等待 3 秒 | V2 提交后与填充使用同一维度锁。原版 Redis 身份在生产切流时撤销，所有旧 TCP 连接同时断开。旧键清理覆盖整个退役前缀，含数据库排序规则接受的重音别名。 |
| version:merchant:{merchantNo} | 随商户失效 | 原商户失效入口所用键；项目实现不得依赖此键作授权。 |
| aws:token:{tokenHash} | 到签名 exp，默认 5 分钟 | 短期签发上下文，不保存原 token，缺失时按持久状态和签名重新验证；每次下载重验发布/文件/项目状态。S3 下载签名不超过剩余有效期。 |
| aws:idem:{subjectId}:{projectId}:{operation}:{keyHash} | 24 小时 | subjectId 为规范编码的 user:<userId> 或 service:<固定作业名>；keyHash 为原始键 SHA-256。保存已提交结果指针；先查数据库唯一请求键，同键不同载荷 409；缓存丢失时复用 MySQL 结果。上传 complete 的缓存指针指向同一持久任务；重放时读该任务的最新确认状态，不缓存固定的 202 响应。 |

版本 1 无需 Kafka。tb_file_operation_task 在业务事务内记录 UPLOAD_CONFIRM、COPY、PURGE、ORPHAN_CLEANUP、STORAGE_MIGRATE、CACHE_EVICT 等任务。按 (status,next_retry_at,id) 分批 SELECT FOR UPDATE SKIP LOCKED，提交领取并设置租约，再执行外部 I/O。按领取版本比较后提交结果；租约过期重新领取。复制/迁移先 HEAD 验证目标键与预期摘要，删除把已不存在视为成功。

以下为可配置调度默认值。操作重试间隔 min(3600,30×2^(attempts−1)) 秒，最多 10 次，失败转 ALERT，并上报任务号、类型及最多 512 字符脱敏错误。相同业务键用于重放。按项目/账期加数据库锁；单项目失败不回滚其他项目。

| 作业 | UTC 调度、处理与重复执行 |
|---|---|
| AwsUsageAggregationJob | 每日 00:00 固化前日结束快照，按有效状态及截止时刻计算；将原始快照持久化，后续重算读取固定输入。汇总已记录的上传尝试与跳转事件。缺快照标记待核查，禁止用当前库存冒充历史快照。 |
| AwsBillingJob | 快照完成后每日 00:15 计算前日，月初在上月每日账单齐全后计算上月；项目/账期锁及唯一键防止多实例重复，冻结不可覆盖。 |
| AwsReconciliationJob | 每分钟领取至多 100 个到期任务；每小时按项目游标扫描陈旧 Multipart（默认 24 小时）、孤儿对象及 AVAILABLE 缺失。先复核归属、在途任务、宽限期和 HEAD，再补登记或清理；缺失标 FAILED。定期校正目录 path_cache。 |
| AwsRecyclePurgeJob | 每小时按 purge_after,id 领取至多 100 行；到期条件 purge_after ≤ now（recycled_at + 30 days）。锁项目、检查全部发布引用，先标 DELETING，删除成功再标 DELETED。未解除的历史引用保留至下次扫描。 |
