# Nacos 规范

## Namespace

```txt
local
dev
test
uat
prod
```

## Group

```txt
DEFAULT_GROUP
SYSTEM_GROUP
GAME_GROUP
PAY_GROUP
REPORT_GROUP
```

## DataId

```txt
application-gateway-prod.yml
application-user-prod.yml
application-wallet-prod.yml
application-report-prod.yml
```

## 风险等级

| 等级 | 类型 | 规则 |
|---|---|---|
| P0 | DB/Redis/Kafka/支付/密钥 | 必须人工确认 |
| P1 | 限流/灰度/开关 | 需要确认 |
| P2 | 文案/运营配置 | 可按文档修改 |

## Feature Flag

```yaml
feature.xxx.enabled: false
```

生产 Nacos 配置禁止 Cursor 自动修改。
