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
| `backend/scripts/cutover-version-cache.ps1` | 生产切换、逐实例放行、回滚和只读样本预检 |
| `docker-compose.rollback.yml` | 指定已演练的回滚镜像及 Redis 恢复口令 |

---

## 三、部署步骤

### 1. 准备配置

```bash
cp docker/env.example .env
```

在原 Compose 项目和数据卷上部署。填写 MySQL 口令、现有 JWT 签名密钥和存储加密主密钥。为 `REDIS_PASSWORD_V2` 与 `REDIS_PASSWORD` 分别生成不同的随机口令，两项均必填。前者用于升级后的应用，后者用于兼容回滚池。两个模式都关闭 Redis 的 default 身份，指定凭据登录 version-v2。

将 `VERSION_PROBE_MERCHANT`、`VERSION_PROBE_PLATFORM` 和 `VERSION_PROBE_CHANNEL` 指向已有的健康发布样本。须是启用商户，且同一维度有可查询版本号的整包或热更。全新环境可先单独启动并初始化 MySQL，使用经过核准的历史数据或迁移样本建立这条发布记录。只有演示商户、空发布维度或停用项目时预检会失败。

### 2. 构建管理后台静态资源（可选）

```bash
cd frontend
npm ci
npm run build
cd ..
```

### 3. 首次切换前准备回滚镜像

保留上一版兼容 V1.3.2、发布读源、V2 缓存格式及 version-v2 Redis 身份的应用镜像。在独立演练机使用目标迁移版本、脱敏的数据副本和独立密钥。初次切换可从本仓库的以下兼容版本构建，后续以最近一次验证过的发布替换。将输出 ID 写入 `.env` 的 `VERSION_ROLLBACK_IMAGE_ID`。

```bash
git worktree add --detach ../vp-rollback-src 6a9b500a75fe75f7dab57d6f852b5e3a0892adc4
docker build -t version-platform/rollback:compat-6a9b500 ../vp-rollback-src/backend
docker image inspect --format '{{.Id}}' version-platform/rollback:compat-6a9b500
mkdir -p /srv/releases
docker image save -o /srv/releases/vp-compat-6a9b500.tar version-platform/rollback:compat-6a9b500
```

设置 `VERSION_ROLLBACK_IMAGE=version-platform/rollback:compat-6a9b500`。在演练机先执行下面的正常切换，再运行同一脚本的 `-Rollback`。核对实际样本的发布版本、每个回滚容器的镜像 ID 和入口返回值。将该标签、完整 SHA-256 镜像 ID 及镜像归档作为本次回滚件。上线前在生产主机执行 `docker image load -i /srv/releases/vp-compat-6a9b500.tar` 并核对同一 ID。脚本在停止入口前检查镜像存在、ID 一致、应用 JAR 和探针工具可用；构建候选版本后再次检查回滚标签。

把演练中该镜像实际使用的读源记录为 `VERSION_ROLLBACK_READ_SOURCE`。上述镜像使用 `release`。若已验证的兼容镜像仍查询旧配置表，使用 `legacy`，仍须满足 version-v2 Redis 隔离要求。可单独设置 `VERSION_ROLLBACK_PROBE_MERCHANT`、`VERSION_ROLLBACK_PROBE_PLATFORM`、`VERSION_ROLLBACK_PROBE_CHANNEL`，留空的维度沿用正向样本。执行 `pwsh backend/scripts/cutover-version-cache.ps1 -Rollback -CheckOnly` 可在停入口前核查回滚件和该样本。

### 4. 启动生产栈

从仓库根目录使用 PowerShell 7.2 或更高版本及 Docker Compose V2。正向预检在构建前及停流前检查样本。对于 V1.3.0 之前的数据，它同时检查当前旧表和预计迁移结果。显式默认项目会保留，已停用的默认项目会阻止升级。没有默认项目时，迁移仅复用该商户唯一且启用的项目，其余情况新建启用项目。现有发布占用其维度，其他维度按发布时间、源 ID 选择导入行。已完成 V1.3.0 的数据库检查实际兼容项目或旧表回退。已有运行入口时还会查询实际版本接口。

```bash
pwsh backend/scripts/cutover-version-cache.ps1 -CheckOnly
pwsh backend/scripts/cutover-version-cache.ps1
docker compose -f docker-compose.prod.yml ps
```

脚本先构建镜像，再停 Nginx 和旧实例，使用原数据卷建立新 Redis ACL。三个后端全部通过 Compose 就绪检查后，脚本逐个直连容器内的 `/api/v1/version`。每个响应须为 HTTP 成功、`code=0`，且含已发布的 package 或 hot 版本。随后单独开启 Nginx，从主机的实际发布端口复验同一商户与维度。停入口后的任一步失败，脚本以非零退出并停止 Nginx。

### 5. 失败后的回滚与验证

保留 MySQL、Redis 数据卷与原项目名。确认 `.env` 含已演练的标签、ID、读源、样本和两个独立口令。入口已关闭时也可回滚。脚本按演练读源核查样本，`legacy` 只检查启用商户的旧表发布。随后停止候选实例并恢复 version-v2 的回滚口令。Compose 先创建三个停止状态的后端，逐一核对 `.Image` 和未运行状态，三者全部匹配后按这些容器的不可变 ID 启动。标签若在预检后被替换，未批准镜像的应用入口与 Flyway 都不会执行。脚本等待健康检查并逐实例核查版本查询，最后开启并复验 Nginx。

```bash
docker compose -f docker-compose.prod.yml stop nginx
pwsh backend/scripts/cutover-version-cache.ps1 -Rollback
docker compose -f docker-compose.prod.yml -f docker-compose.rollback.yml ps
docker compose -f docker-compose.prod.yml -f docker-compose.rollback.yml exec -T redis sh -ec 'REDISCLI_AUTH="$REDIS_PASSWORD_V2" redis-cli --user version-v2 -e PING; ! redis-cli -e PING >/dev/null 2>&1'
docker compose -f docker-compose.prod.yml -f docker-compose.rollback.yml exec -T backend-1 sh /opt/version/check-version.sh
docker compose -f docker-compose.prod.yml -f docker-compose.rollback.yml exec -T backend-2 sh /opt/version/check-version.sh
docker compose -f docker-compose.prod.yml -f docker-compose.rollback.yml exec -T backend-3 sh /opt/version/check-version.sh
```

从生产主机另行测试对外地址，将下面示例替换为配置的商户、平台和渠道。核对响应中的版本号与演练记录一致。HTTP 200 的业务错误与没有发布版本的 `code=0` 均会被脚本拒绝。

```bash
curl --fail --silent --show-error --get http://127.0.0.1/api/v1/version \
  --header 'X-Merchant-No: M10001' --data-urlencode 'platform=android' --data-urlencode 'channel=official'
```

### 6. 管理后台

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
2. 生产缓存使用独立的 version:v2 命名空间，按规范化维度及数据库读源代次保存，TTL 600s 加随机抖动。
3. **Redisson 锁**：缓存 miss 时防击穿，避免 MySQL 被打爆。
4. **Nginx + 3 Java**：`least_conn` 分摊连接，Tomcat 400 线程/实例。
5. 客户端查询在命中缓存前也向 MySQL 核对商户和发布代次。容量验收需测量实际数据库吞吐量。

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

### 下载网关与历史地址

生产 nginx 使用实际连接的客户端 IP 覆盖下载请求的 `X-Forwarded-For`。后端通过 `AWS_DOWNLOAD_TRUSTED_PROXIES` 指定能提供该头的直接代理，以逗号分隔精确 IP 或运维控制的 DNS 名称。Compose 默认使用内部服务名 `nginx`，其他部署默认使用连接对端地址。多个入口代理需分别列出，且每个入口都需覆盖客户端传入的地址头。网关只保存解析后的首个合法客户端 IP 的 SHA-256 摘要；代理不匹配、无法解析或缺少有效头时，保存直接对端 IP 的摘要。

下载网关签发五分钟有效的文件令牌。每个后端实例使用相同的 `AWS_DOWNLOAD_SIGNING_KEYS`。该变量接受以逗号分隔的 1 至 4 把密钥，每把密钥为 32 个随机字节的标准 Base64 编码。第一把用于签发，所有密钥均可验签。轮换时先把新密钥加在旧密钥之后部署到所有节点，再把新密钥移到首位，旧签发节点全部替换且经过十分钟后即可移除旧密钥。未单独配置时，服务从现有 JWT 密钥按下载用途派生独立的签名密钥。首次切换到显式密钥时，客户端可重新调用版本检查获取新链接。

导入的外部文件支持以单个 `/` 开头的同源路径。历史绝对地址应先核实其 HTTPS 来源，再把完整来源填入 `AWS_DOWNLOAD_EXTERNAL_ORIGINS`，例如 `https://cdn.example.com,https://archives.example.com:8443`。原生 S3 文件按持久化的发布版本或发布副本生成有效期至多 60 秒的浏览器 GET 地址。下载流水以服务端生成的 HTTP 请求 ID 计量，记录签发时可知的字节数；历史大小未知时按零字节估算，该次请求仍计数。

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
