---
feature_id: FEATURE-hot-update
status: testing
test_env: docker-local
test_date: 2026-06-08
---

# 测试日志 — Docker 本地环境

## 环境

| 项 | 值 |
|---|---|
| MySQL | Docker `mysql:8.0`，3306，root/root123，库 `version_platform` |
| Redis | Docker `redis:7-alpine`，6379，无密码 |
| 后端 | `SPRING_PROFILES_ACTIVE=local`，端口 8080 |
| 启动 | `docker compose up -d` + `mvn spring-boot:run` |

## 修复项（测试过程中）

1. Redisson 空 password 导致 AUTH 失败 → 移除 `spring.data.redis.password`，显式配置 `spring.redis.redisson.config`
2. `AwsS3Properties` 重复 Bean → 去掉 `@Component`，仅 `@EnableConfigurationProperties`
3. 客户端 JSON 字段 `packageInfo` → 改为 `package`（`@JsonProperty`），Redis 缓存与接口字段一致

## 冒烟测试结果

| 用例 | 结果 | 说明 |
|---|---|---|
| POST /version/merchant | PASS | 创建 M10001 |
| POST /version/config (package) | PASS | 草稿 id=1 |
| POST /version/config (hot) | PASS | 草稿 id=2 |
| PUT /version/config/{id}/publish | PASS | 整包+热更发布 |
| GET /api/v1/version | PASS | code=0，字段 `package`+`hot` 符合设计文档 |
| 二次 GET（Redis 缓存） | PASS | 缓存 Key 正常，无反序列化错误 |
| GET /version/merchant/list | PASS | total=1 |
| Redis Key | PASS | 存在 `app:local:version:cfg:M10001:android:official` |

## 未测项（待你验收时可补）

- AWS S3 上传（需配置 `aws.s3.enabled=true`）
- 前端 UI 手工走查
- 压测 / JMeter 高并发 QPS

## 结论

Docker + 后端核心链路 **通过**，可进行人工验收。
