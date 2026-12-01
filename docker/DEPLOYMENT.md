# 生产部署与容量规划

目标：**App 热更接口 `GET /api/v1/version` ≥ 10,000 QPS**（缓存命中为主）。

---

## 一、架构

```txt
客户端 App
    ↓
Nginx (80) — 负载均衡 / 静态管理页
    ↓
Java x3 (8080) — Spring Boot，Redis 缓存 + Redisson 防击穿
    ↓
Redis 7 — 版本配置热数据
MySQL 8 — 管理端 + 缓存未命中回源（低 QPS）
```

---

## 二、文件清单

| 文件 | 说明 |
|---|---|
| `docker-compose.prod.yml` | 生产：Nginx + Java×3 + Redis + MySQL |
| `docker-compose.yml` | 本地开发：仅 MySQL + Redis |
| `docker/env.example` | 环境变量模板 → 复制为 `.env` |
| `docker/mysql/init/01-schema.sql` | 表结构初始化 |
| `docker/mysql/init/02-seed-demo.sql` | 可选演示数据 |
| `docker/mysql/my.cnf` | MySQL 调优 |
| `docker/redis/redis.conf` | Redis 2G + LRU |
| `docker/nginx/nginx.conf` | 反向代理 + 静态前端 |
| `backend/Dockerfile` | Java 21 镜像构建 |

---

## 三、部署步骤

### 1. 准备配置

```bash
cp docker/env.example .env
# 编辑 .env 修改 MYSQL_* / REDIS_* / AWS_*
```

### 2. 构建管理后台静态资源（可选）

```bash
cd frontend
npm ci
npm run build
cd ..
```

### 3. 启动生产栈

```bash
docker compose -f docker-compose.prod.yml --env-file .env up -d --build
docker compose -f docker-compose.prod.yml ps
```

### 4. 验证

```bash
# 健康检查
curl http://127.0.0.1/health

# 热更接口（经 Nginx）
curl -s "http://127.0.0.1/api/v1/version?platform=android&channel=official" \
  -H "X-Merchant-No: M10001"
```

### 5. 管理后台

浏览器访问 `http://<服务器IP>/`（Nginx 挂载 `frontend/dist`）。

---

## 四、服务器规格建议

### 方案 A：单机 Docker（最低满足 1 万 QPS）

| 资源 | 规格 | 分配 |
|---|---|---|
| **CPU** | **8 核** | Nginx 2C + Java×3 各 1.5C + Redis 1C + MySQL 2C |
| **内存** | **16 GB** | Java×3 各 768M~1G + Redis 2G + MySQL 4G + 系统 2G |
| **磁盘** | **100 GB SSD** | MySQL 数据 + Redis AOF + 日志 |
| **网络** | **≥ 100 Mbps** | 1 万 QPS × ~1KB ≈ 80 Mbps 峰值带宽 |

**预估承载（缓存命中率 ≥ 99%）：**

| 指标 | 数值 |
|---|---|
| `/api/v1/version` QPS | **12,000 ~ 18,000**（3 实例聚合，保守按 12k 规划） |
| P99 延迟 | **< 50 ms**（命中 Redis） |
| 管理端 API QPS | **500+**（非瓶颈） |

### 方案 B：推荐生产（余量 + 高可用）

| 组件 | 规格 | 数量 |
|---|---|---|
| 应用层 | 8C16G | 2 台（各跑 Nginx + Java×3） |
| Redis | 4C8G | 1 台（或 Redis Cluster 3 节点） |
| MySQL | 4C8G SSD | 1 主（管理端写少读少） |

**预估承载：20,000 ~ 30,000 QPS**（双机 + 缓存命中）。

### 方案 C：预算紧张（风险较高，不建议正式 1 万 QPS 峰值）

| 资源 | 规格 |
|---|---|
| 4C8G | 1 台，Java×2 |

**预估：5,000 ~ 8,000 QPS**，需压测验证，**不满足 1 万 QPS 硬性要求**。

---

## 五、为何能到 1 万 QPS

1. **读多写少**：App 只读已发布配置，管理端发布频率低。
2. **Redis 缓存**：Key `app:prod:version:cfg:{merchant}:{platform}:{channel}`，TTL 600s + 抖动。
3. **Redisson 锁**：缓存 miss 时防击穿，避免 MySQL 被打爆。
4. **Nginx + 3 Java**：`least_conn` 分摊连接，Tomcat 400 线程/实例。
5. **MySQL 几乎不参与热路径**：miss 率 < 1% 时 DB QPS < 100。

---

## 六、压测建议（验收 1 万 QPS）

```bash
# wrk 示例（需安装 wrk，Linux 压测机与服务器同机房）
wrk -t8 -c500 -d60s -H "X-Merchant-No: M10001" \
  "http://<服务器IP>/api/v1/version?platform=android&channel=official"
```

**通过标准：**

- 平均 QPS ≥ 10,000 持续 60s
- 错误率 < 0.1%
- P99 < 100ms

压测前务必：**先发布版本配置**，保证 Redis 预热（先打 1 分钟预热再计 QPS）。

---

## 七、运维注意

| 项 | 说明 |
|---|---|
| 发布新版本 | 管理端发布后 **立即删** 对应 `version:cfg` 缓存 |
| 商户停用/修改 | **已支持** 按商户批量删 `version:cfg:{merchantNo}:*` |
| Redis 内存 | 2G 可存数十万 Key，版本配置场景足够 |
| MySQL 备份 | 每日 mysqldump 或云快照 |
| 日志 | Nginx access.log + Java stdout 接入 ELK 可选 |

---

## 八、数据库手工初始化（不用 Docker 时）

```bash
mysql -uroot -p < docker/mysql/init/01-schema.sql
# 可选
mysql -uroot -p version_platform < docker/mysql/init/02-seed-demo.sql
```

Java 启动时 Flyway 也会执行 `backend/src/main/resources/db/migration/`（`IF NOT EXISTS` 安全）。

---

## 九、AWS S3

管理端上传在 `.env` 中配置：

```env
AWS_S3_ENABLED=true
AWS_S3_BUCKET=your-bucket
AWS_ACCESS_KEY_ID=...
AWS_SECRET_ACCESS_KEY=...
AWS_CDN_BASE_URL=https://cdn.example.com
```

上传走 `/version/upload/*`，与 App 热更读接口分离，不影响 1 万 QPS 读路径。

### 文件中心普通桶的保留前缀

`/api/aws/**` 的普通桶使用专用 IAM 用户或角色写入项目的 `objects/` 与 `.file-center/published/`。部署时将策略模板的 Statement 合并到现有桶策略，替换 Bucket、项目根前缀、账号和文件中心专用主体的完整 ARN。商业区、GovCloud 和中国区使用各自的 ARN 分区。文件中心存储配置使用长期 Access Key。请把模板中的文件中心主体替换为该配置对应 IAM 用户的完整 ARN（包含路径）。[保留前缀策略模板](aws/file-center-reserved-prefix-policy.json)

策略显式拒绝其他主体向上述两个前缀 PUT、复制、恢复和删除对象。浏览器仅取得绑定上传键和 MPU 的分片签名，文件中心每代分配新的发布键。专用主体的授权需允许 GetBucketPolicy、GetBucketVersioning、ListBucketVersions、读写所需对象和分片操作。请将修改桶策略、生命周期及复制配置的权限授予独立的部署主体，并让这两个前缀永久排除第三方生命周期清理和复制写入。

为每个项目部署后，检查实际桶策略并用另一无特权主体试写保留前缀，预期收到 AccessDenied。运行时会在普通桶打开上传、生成发布副本和按受控代次清理时读取桶策略。缺少可验证的专用主体拒绝规则时，此路径进入人工复核。逐项目精确前缀及专用桶的所有项目同类前缀均受支持。

普通桶迁移由工作者调用 `MigrationCopyVerifier.copy` 完成服务器端复制。目标凭证需要读取源桶中的已绑定对象或版本，使用 KMS 时还需源密钥的解密权限。源和目标使用同一 AWS 分区，或使用同一个兼容 S3 服务的已授权端点。工作者在目标项目的 `objects/migrations/` 下单独登记暂存键，再在 `.file-center/published/` 下登记下载键。两次 S3 写入均保留各自的代次标识与回执。

### 文件中心 Batch 校验的 IAM 配置

普通桶及启用版本控制的桶都需保护项目根下的 `.checksums/`。将模板中该前缀和 `.checksums/*/reports/` 的两条 Deny 合并到桶策略。前者仅放行存储配置的 IAM 用户和专用 Batch 执行角色，后者仅放行该 Batch 角色。每个项目根分别填写其配置对应的 IAM 用户。不同配置可使用同一账号下的不同用户。

策略中保留 IAM 用户完整路径、标点和大小写，例如 `user/team!blue/uploader`。若路径包含字面量 `*` 或 `?`，请将该主体所在 Deny 的条件操作符设为 `StringNotEquals`，从而进行区分大小写的字面比较。路径包含字面量 `${` 时，在 2012-10-17 版策略中将其中的美元符写为 `${$}`。例如实际路径 `team/${principal}/uploader` 在策略中写为 `team/${$}{principal}/uploader`。服务核对解析后的完整 ARN。[IAM 用户名与路径](https://docs.aws.amazon.com/IAM/latest/APIReference/API_CreateUser.html) · [IAM 条件操作符](https://docs.aws.amazon.com/IAM/latest/UserGuide/reference_policies_elements_condition_operators.html) · [IAM 策略中的特殊字符](https://docs.aws.amazon.com/IAM/latest/UserGuide/reference_policies_variables.html)

服务端在提交和轮询作业时，用该存储配置中的 Access Key 和 Secret Key 调用 STS GetCallerIdentity，核对已验证账号、ARN 分区和 IAM 用户身份，将完整主体 ARN 写入作业回执。管理人员可用相同配置的凭据运行 `aws sts get-caller-identity --query Arn --output text` 核对主体。启用 Bucket owner enforced，或授予服务读取桶 ACL、对象及其版本 ACL 的权限。服务还需要读取桶策略、所有权控制、报告对象和版本清单。[AWS STS GetCallerIdentity](https://docs.aws.amazon.com/STS/latest/APIReference/API_GetCallerIdentity.html)

生产 Compose 使用 `AWS_STORAGE_MASTER_KEY` 读取该部署持久保存的 32 字节 Base64 主密钥，以解密各存储配置的凭据；滚动升级时沿用原主密钥。通过 `AWS_UPLOAD_BATCH_ROLE_NAME` 指定专用 **Batch 执行角色**，默认值为 `AwsFileCenterBatchChecksum`。该名称可包含 IAM 路径。为各存储配置所在的账号创建相应角色，并在策略的 Batch 例外中填写其完整 ARN。角色信任策略只授予 `batchoperations.s3.amazonaws.com` 代入权限。将服务用户的 `iam:PassRole` 限于该角色及此服务，授予创建与查询校验作业所需的 S3 Control 权限。执行角色需要读取输入清单及指定对象版本并写入报告，使用 KMS 时还需相应密钥权限。限制能够修改桶策略、代入该角色或代传该角色的主体，并让生命周期及复制规则排除校验前缀。[AWS Batch Operations 角色与权限](https://docs.aws.amazon.com/AmazonS3/latest/userguide/batch-ops-iam-role-policies.html)
