---

feature_id: FEATURE-xxx
status: draft
-------------

# Backend Design

## 一、模块范围

新增：

* risk-service

禁止修改：

* user-service
* wallet-service

## 二、接口设计

| 接口 | 方法 | 路径 | 说明 |
| -- | -- | -- | -- |

## 三、数据库设计

新增表：

* tb_risk_rule
* tb_risk_event

修改表：

* 无

## 四、缓存设计

是否需要Redis：

是/否

Redis Key：

risk:user:{userId}

## 五、Kafka设计

消费Topic：

* topic.user.register
* topic.payment.success

生产Topic：

* topic.risk.event

## 六、Nacos配置

新增配置：

risk.rule.switch=true

## 七、XXL-JOB

是否需要：

是/否

任务：

risk-stat-job

## 八、风险点

说明：

## 九、开发边界

允许修改：

禁止修改：
