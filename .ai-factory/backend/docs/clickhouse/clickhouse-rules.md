# ClickHouse 报表规范

## 定位

ClickHouse 用于：

- 业务事件明细
- 订单/充值/下注流水分析
- 广告/渠道/用户报表
- 小时/日/月聚合
- 后台报表查询

ES 不作为业务报表口径来源。

## 架构

```txt
MySQL 业务库
↓
Kafka
↓
ClickHouse 明细表
↓
ClickHouse 聚合表
↓
后台报表
```

## 表命名

```txt
event_xxx_log
report_xxx_hourly
report_xxx_daily
report_xxx_summary
```

## 口径

- T+0 实时/准实时
- T+1 离线聚合
- 指标必须有口径文档
