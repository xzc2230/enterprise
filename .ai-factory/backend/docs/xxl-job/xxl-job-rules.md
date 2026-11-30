# XXL-JOB 定时任务规范

定时任务统一 XXL-JOB。

每个任务必须说明：

- jobName
- cron
- handler
- 幂等方式
- Redisson 锁
- 超时
- 重试
- 报警

规则：

- 任务必须幂等
- 多实例必须加锁
- 批处理必须分页
- 禁止一次性扫全表
