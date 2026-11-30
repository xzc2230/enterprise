# AI 开发总控规则 Enterprise v1.0

## 1. 总原则

```txt
扫描旧项目，只理解现状，不继承混乱风格。
新功能统一按新规范开发。
旧代码不主动重构。
所有开发、修改、重构都必须经过 AI Factory。
Cursor 开发中不要频繁询问。
Cursor 自己跑环境、测试、构建。
测试完输出日志和验收文档，再交给开发人工验收。
```

## 2. 独立目录

所有 AI 工厂内容放在：

```txt
.ai-factory/
```

禁止把 AI 工厂文档散落到项目原有 `docs/`、`backend/`、`frontend/`、`api/` 目录。

## 3. 目录边界

| 目录 | 用途 |
|---|---|
| `.ai-factory/requirements/` | 需求 |
| `.ai-factory/api/` | OpenAPI、接口契约、错误码 |
| `.ai-factory/backend/` | Java 后台规范、设计、开发记录 |
| `.ai-factory/frontend/` | Vue/Figma 前端规范、设计、开发记录 |
| `.ai-factory/testing/` | 测试规范 |
| `.ai-factory/release/` | 发布规范 |
| `.ai-factory/team/` | 多人协作 |
| `.ai-factory/tech-debt/` | 技术债务 |
| `.ai-factory/factory/` | 项目模式、版本、Skill Registry |
| `.ai-factory/environment/` | 环境说明 |
| `.ai-factory/security/` | 安全规范 |

## 4. 人工确认节点

以下节点必须人工确认：

1. 项目扫描结果
2. 需求文档
3. API 设计
4. 架构 Review
5. 后端开发设计
6. 前端开发设计
7. DB/Redis/Kafka/ClickHouse/Nacos/XXL-JOB 设计
8. Code Review
9. 自测结果
10. 验收报告
11. Release Review
12. 生产发布

## 5. Cursor 自动执行

当文档状态为 `approved` 后，Cursor 可以自动：

- 安装依赖
- 编码
- 运行测试
- 构建
- 自动修复最多 3 轮
- 输出实现日志
- 输出测试日志
- 输出验收报告

## 6. 自动修复

```txt
第一次失败：分析并修复
第二次失败：继续修复
第三次失败：停止并输出失败原因、日志、建议
```

## 7. 技术冻结口径

- Java 21 + Spring Boot 3.x
- Vue3 + Vite + TypeScript
- 管理后台沿用 RuoYi 权限体系
- MySQL 存业务事实数据
- Redis 作为缓存，禁止本地缓存
- Redisson 作为分布式锁
- Kafka 作为唯一 MQ
- ClickHouse 作为业务报表和流水分析
- Elasticsearch 只用于日志搜索和排错
- Nacos 作为注册中心、配置中心、Feature Flag、灰度配置
- XXL-JOB 作为定时任务
- GitLab + Jenkins + Docker 作为 CI/CD

## 8. 安全

禁止在日志、文档、测试报告中输出：

- password
- token
- secret
- access key
- private key
- 完整手机号
- 完整邮箱
- 银行卡
- 身份证
