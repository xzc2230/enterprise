# AWS 配置诊断与权限指南

实现用户要求的一个测试入口、具体权限失败提示和配置指南，沿用此前确认的只读测试规则。

每个配置只显示一个“测试配置”按钮。`POST /api/aws/storage-configs/{id}/diagnostics` 使用原有可见性、测试权限及配置锁，返回 HeadBucket、GetCallerIdentity、ListObjectVersions 三项的通过/失败/未执行、对应 IAM Action、桶 ARN、AWS 请求编号、耗时和修复提示。S3 的通用 403 不被解释为确定缺失某一条 Allow。GetCallerIdentity 不要求额外 IAM Allow。异常原始消息、凭证和签名均不输出。

原 `/test` 接口的结构、状态码及 `/cleanup` 的清理语义保持兼容。连接测试不上传、删除探针，也不创建 Batch 任务。历史探针维护收纳到报告中单独展开、明确确认，不自动执行。测试和清理的前端超时为 60 秒，覆盖后端 45 秒诊断预算。

`/aws/permissions` 复用存储列表权限，支持带入配置和可见项目。策略生成前验证账号、Region、Bucket、应用 IAM 用户 ARN、角色、明确目录、前端 Origin 和可选 KMS Key。生成应用策略、角色信任、Batch 角色策略、三类桶保护规则和 CORS；KMS 语句按需增加。声明这些 JSON 的作用位置、合并方式及实际完整上传验证步骤，不自动修改 AWS。指南引用 AWS 官方权限映射、Batch、STS 与 CORS 文档。

只读成功不代表上传、下载、版本删除、角色传递、角色信任、桶保护规则、CORS 或 KMS 已被完整验证。这些能力明确标记为未验证，并提供具体动作、资源范围、控制台位置及验证步骤。
