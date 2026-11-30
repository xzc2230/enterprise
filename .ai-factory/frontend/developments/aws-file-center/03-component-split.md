---
feature_id: FEATURE-aws-file-center
status: approved
---

# 组件契约与上传状态机

| 组件 | 输入、输出与职责 |
|---|---|
| FileManager | 拥有 merchant/project/folder、分页、关键字和 selectedFileId。按查询上下文丢弃旧响应；动作完成后刷新对应文件夹和详情。 |
| ProjectTree | 接收授权节点、当前项目和可用权限；选择项目、目录、配置入口或回收站时通知父页。 |
| FileTable | 接收目录、分页结果、选择集合与加载状态；发出导航、选择、分页、重命名、移动、复制、回收或恢复意图。批量操作逐项报告结果，仅重试失败项。 |
| FileDetail | 按选中 ID 读取元数据、S3 信息、发布引用、月下载及估算费用；按钮按权限和状态决定，发布中的文件阻止回收，回收中不可发布。 |
| MultipartUploader | 接收 projectId、folderId 和本地文件，发出 progress({fileName,percent})、completed(AwsFileObject)、failed({fileName,message})。在浏览器增量计算整个文件的 SHA-256，initiate/complete 提交相同 64 位小写十六进制 sha256，以 uploadId、partNumber、ETag 管理会话。保留原 complete 请求体、uploadId 和幂等键；202 UPLOADING 后在相同身份、项目上下文内按 Retry-After 重放同一 complete 请求，仅需 aws:file:upload。200 AVAILABLE 通知完成；422 UPLOAD_FAILED 进入失败终态，停止轮询并显示 requestId。权限丢失则停止重放。 |
| ReleaseForm / FilePicker | 选择项目、平台、渠道、类型、版本与同项目 AVAILABLE 文件，按角色排序；保存/发布发出 saved(releaseId)、published(releaseId)。 |
| BillingList / BillDetail / EstimateNotice | 共享筛选类型、币种格式及估算声明。重算刷新同一账单，冻结后重读状态。导出使用服务端文件。 |

队列状态：排队 → 初始化 → 分片上传 → 校验中 → 完成。单文件 16 MiB/片，最多三片并发，进度按已传字节计算。在途失败转重试中，每片最多自动重试三次；签名过期向平台重签当前分片（默认 15 分钟）。暂停停止调度并保留成功分片；继续仅上传未确认分片。取消调用 abort 成功后进入已取消，失败保留可重试提示。超限失败可手动继续；完成校验提交成功且 AVAILABLE 才通知发布选择器。保留可访问的文本状态和按钮标签，上传百分比不能替代服务端完成确认。
