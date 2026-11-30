# Flyway / Schema Governance

- 已上线 migration 禁止修改
- 新增表/字段必须新建 migration
- 破坏性变更必须人工确认
- 数据库回滚必须单独文档
- 生产库不允许 Cursor 自动执行破坏性 SQL
