# Elasticsearch 日志规范

ES 用于：

- Java error log
- Nginx access log
- trace 日志
- 排错日志
- 关键词搜索

ES 不用于：

- 财务流水
- 充值/下注报表口径
- 核心业务统计口径

原则：

```txt
ClickHouse 管业务数据和报表。
Elasticsearch 管日志搜索和排错。
```
