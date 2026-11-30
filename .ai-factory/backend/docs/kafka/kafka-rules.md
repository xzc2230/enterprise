# Kafka 规范

## Topic

```txt
topic.{domain}.{event}
```

## Consumer Group

```txt
cg-{service}-{purpose}
```

## 必填设计

| 项 | 说明 |
|---|---|
| topic | 主题 |
| partition | 分区 |
| producer | 生产者 |
| consumer | 消费者 |
| groupId | 消费组 |
| concurrency | 消费并发 |
| batchSize | 批量大小 |
| retry | 重试 |
| dlq | 死信 |
| idempotentKey | 幂等键 |

## 批量消费

大流量场景默认批量消费：

```yaml
consumer:
  concurrency: 20
  batch-size: 100
  aggregate-window-ms: 500
```

## 失败处理

```txt
消费失败 -> 重试 -> DLQ -> 报警
```
