# Version Platform Backend

Spring Boot 3 + Java 21，提供：

- 客户端高并发版本检查 `GET /api/v1/version`（Redis + Redisson 防击穿）
- 管理端商户/版本 CRUD
- AWS S3 文件上传（配置就绪后启用）

## 启动前准备

1. MySQL 8、Redis
2. 复制 `src/main/resources/application-local.yml.example` 为 `application-local.yml` 并填写连接信息
3. 填写 AWS 配置（见 `application.yml` 中 `aws.s3` 段）

## 启动

```bash
cd backend
mvn spring-boot:run -Dspring-boot.run.profiles=local
```

默认端口 `8080`。

## AWS S3 配置项

在 `application-local.yml` 或环境变量中设置：

| 配置 | 环境变量 | 说明 |
|---|---|---|
| `aws.s3.enabled` | — | `true` 启用上传 |
| `aws.s3.region` | `AWS_REGION` | 区域 |
| `aws.s3.bucket` | `AWS_S3_BUCKET` | 桶名 |
| `aws.s3.access-key` | `AWS_ACCESS_KEY_ID` | 访问密钥 |
| `aws.s3.secret-key` | `AWS_SECRET_ACCESS_KEY` | 秘密密钥 |
| `aws.s3.cdn-base-url` | `AWS_CDN_BASE_URL` | 对外 CDN 域名（可选） |
