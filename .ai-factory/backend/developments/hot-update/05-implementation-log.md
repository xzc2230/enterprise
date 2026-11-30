---
feature_id: FEATURE-hot-update
status: coding
---

# 实现日志 — 热更新 / 强更（项目落地）

## 项目目录

| 路径 | 说明 |
|---|---|
| `backend/` | Spring Boot 3.2 + Java 21 可运行工程 |
| `frontend/` | Vue3 + Vite 管理后台 |

设计文档仍在 `.ai-factory/`，业务代码已迁移至上述目录。

## 高并发 `/api/v1/version`

- Redis 缓存 Key：`app:{profile}:version:cfg:{merchantNo}:{platform}:{channel}`
- TTL 300s + 随机抖动 0–60s
- 商户不可用空值缓存 60s（防穿透）
- Redisson 分布式锁防缓存击穿
- 发布/编辑时主动 evict

## AWS S3 上传

- 配置项：`aws.s3.*`（见 `backend/README.md`）
- 接口：`POST /version/upload/package`、`POST /version/upload/hot`
- 前端：`AwsUpload` 组件已接入版本配置表单

## 构建验证

- `backend`: `mvn compile` 通过
- `frontend`: `npm run build` 通过

## 本地启动

1. 复制 `application-local.yml.example` → `application-local.yml`
2. 配置 MySQL、Redis；AWS 可稍后开启
3. `mvn spring-boot:run -Dspring-boot.run.profiles=local`
4. `cd frontend && npm run dev`
