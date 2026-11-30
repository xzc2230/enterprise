# 发布规范

发布前必须检查：

- 需求 done
- 后端验收通过
- 前端验收通过
- DB migration 确认
- Kafka Topic 确认
- ClickHouse 表确认
- Nacos 配置确认
- Jenkins 构建通过
- 回滚方案确认

Cursor 不允许直接生产发布。
