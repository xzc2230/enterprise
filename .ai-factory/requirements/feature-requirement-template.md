---
feature_id: FEATURE-xxx
title: TODO
status: draft
ai_status: pending
owner: TODO
priority: P1
created_at: YYYY-MM-DD
updated_at: YYYY-MM-DD
figma_url: ""
---

# 功能需求模板

## 1. 基本信息

| 项 | 内容 |
|---|---|
| 功能名称 | TODO |
| 使用端 | 管理后台 / H5 / 用户端 |
| 优先级 | P0/P1/P2 |
| 负责人 | TODO |

## 2. 需求背景

TODO

## 3. 页面/Figma

| 页面 | 路由 | Figma 节点 | 说明 |
|---|---|---|---|

## 4. 权限

| 角色 | 权限码 | 说明 |
|---|---|---|

## 5. 接口

| 接口 | 方法 | 路径 | 说明 | 是否幂等 |
|---|---|---|---|---|

## 6. 业务逻辑

### 主流程

1. TODO

### 异常流程

| 场景 | 处理 |
|---|---|

## 7. 数据库

| 表 | 说明 | 新增/修改 |
|---|---|---|

## 8. 高并发

### Redis

| Key | TTL | 说明 |
|---|---|---|

### Kafka

| Topic | Consumer | 批量消费 | 并发数 | 说明 |
|---|---|---|---|---|

### 分表

| 表 | 分表键 | 规则 |
|---|---|---|

### ClickHouse

| 表 | 明细/聚合 | 说明 |
|---|---|---|

## 9. Nacos

| dataId | group | key | 默认值 | 风险 |
|---|---|---|---|---|

## 10. XXL-JOB

| 任务 | Cron | 幂等 | 锁 |
|---|---|---|---|

## 11. 前端要求

| 项 | 要求 |
|---|---|
| loading | TODO |
| empty | TODO |
| error | TODO |
| timeout | TODO |
| i18n | TODO |
| third-party | TODO |

## 12. 验收标准

- [ ] API 正确
- [ ] 页面正确
- [ ] 权限正确
- [ ] loading/empty/error 正确
- [ ] 超时处理正确
- [ ] 构建通过
- [ ] 回滚方案明确
