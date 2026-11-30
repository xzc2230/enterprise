# 高并发后端规范

## 缓存

统一 Redis，禁止本地缓存：

```txt
❌ Caffeine
❌ Guava Cache
❌ ConcurrentHashMap
❌ static Map
```

## Kafka

MQ 统一 Kafka。

必须设计：

- topic
- consumer group
- partition
- consumer concurrency
- batch size
- retry
- DLQ
- 消息幂等
- consumer lag 监控

大流量场景必须考虑批量消费和消息聚合。

## 分表

根据业务选择：

- user_id
- order_no
- tenant_id
- app_id

禁止跨分表深分页。

## 报表

```txt
MySQL
↓
Kafka
↓
ClickHouse
↓
后台报表
```

禁止直接扫 MySQL 做重报表。

## 锁

统一 Redisson，禁止手写 Redis SETNX 锁。

## 事务

优先：

```txt
本地事务 + Outbox + Kafka + 最终一致
```

禁止大事务。
