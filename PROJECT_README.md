# 热更新版本管理平台

```txt
backend/     Spring Boot 后端（客户端高并发接口 + 管理端 + AWS S3）
frontend/    Vue3 管理后台
.ai-factory/ AI Factory 设计与规范（文档）
```

## 快速开始

### 0. Docker（MySQL + Redis）

本地开发：

```bash
docker compose up -d
```

生产全栈（Nginx + Java×3 + Redis + MySQL，**1 万 QPS 方案**）见 [docker/DEPLOYMENT.md](docker/DEPLOYMENT.md)

### 1. 后端

```bash
cd backend
copy src\main\resources\application-local.yml.example src\main\resources\application-local.yml
# Docker 场景下 application-local.yml 已预置 root123，可直接用
set SPRING_PROFILES_ACTIVE=local
mvn spring-boot:run -DskipTests
```

冒烟测试（后端启动后）：

```powershell
powershell -ExecutionPolicy Bypass -File backend\scripts\smoke-test.ps1
```

### 2. 前端

```bash
cd frontend
npm install
npm run dev
```

### 3. 客户端接口（高并发）

```http
GET /api/v1/version?platform=android&channel=official&merchantNo=M10001
X-Merchant-No: M10001
```

缓存策略：Redis + TTL 抖动 + 空值短缓存 + Redisson 锁防击穿。

### 4. AWS S3（你稍后配置）

在 `application-local.yml` 设置：

```yaml
aws:
  s3:
    enabled: true
    region: ap-southeast-1
    bucket: your-bucket
    access-key: YOUR_KEY
    secret-key: YOUR_SECRET
    cdn-base-url: https://cdn.example.com
```

管理端上传接口：

- `POST /version/upload/package` — 整包 APK 等
- `POST /version/upload/hot` — 热更 manifest / 资源
