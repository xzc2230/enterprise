# Java 统一开发规范

## 分层

```txt
Controller -> Service -> Mapper/Repository
```

Controller 只做：

- 参数校验
- 权限注解
- 调用 Service

Service 做：

- 业务逻辑
- 事务
- 幂等
- 缓存
- 状态流转

Mapper/Repository 只做数据访问。

## DTO/VO/Entity

- Entity 不直接返回前端
- Request DTO 不直接入库
- Response/VO 给前端
- BO 给服务内部

## 禁止

- Controller 写业务
- SELECT *
- 无分页查询
- 循环查库
- 大事务
- double/float 表示金额
- 日志打印敏感信息

## 可读性

- 方法只做一件事
- Service 超过 80 行要拆
- 魔法值用枚举/常量
- 复杂业务写注释
