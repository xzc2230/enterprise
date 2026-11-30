# 第三方 SDK 接入规范

第三方 SDK 禁止直接写在页面里。

必须封装到：

```txt
src/plugins/
src/integrations/
```

必须有：

- 初始化状态
- 加载失败处理
- 超时处理
- 降级方案
- debug 日志开关
- 敏感信息脱敏
