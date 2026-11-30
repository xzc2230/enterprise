# Redis 缓存规范

## Key

```txt
app:{env}:{module}:{biz}:{id}
```

## TTL

- 所有缓存必须有 TTL
- 热点缓存 TTL 加随机抖动
- 禁止永久缓存业务数据

## 防穿透

- 参数校验
- 空值短 TTL
- 布隆过滤器可选

## 防击穿

- Redisson 锁重建
- 热点 Key 预热

## 防雪崩

- TTL 随机
- 分批预热
- 限流降级

## 禁止

- 本地缓存
- static map 缓存
- 没 TTL 的业务缓存
