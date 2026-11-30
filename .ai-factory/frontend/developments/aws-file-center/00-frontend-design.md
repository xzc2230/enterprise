---
feature_id: FEATURE-aws-file-center
status: approved
---

# 管理后台交互与权限

Vue 3、TypeScript、Element Plus。路由守卫通过 GET /api/aws/auth/me 恢复当前用户、权限及授权范围，服务端再次验证商户、项目、对象关系。401 清理身份并返回登录，成功后回到原站内路由；403 显示无权限。未授权菜单和动作隐藏，已有资源的业务状态冲突显示原因。

| 页面路由 | 进入权限 | 操作权限（加同一 aws 域前缀） |
|---|---|---|
| /login | 公开 | POST /api/aws/auth/login |
| /aws/storage | aws:storage:list | aws:storage:add、edit、remove、test |
| /aws/projects | aws:project:list | aws:project:add、edit、remove |
| /aws/files（含回收站） | aws:file:list | aws:file:upload、download、move、remove、restore |
| /aws/releases | aws:release:list | aws:release:add、edit、publish、offline |
| /aws/bills、/aws/bills/:id | aws:bill:list | aws:bill:export、recalculate、freeze |
| /aws/price-rules | aws:price:list | aws:price:edit |

三栏文件管理器固定为“项目树 + 文件列表 + 文件详情”。左栏提供商户、项目树、存储配置入口和回收站；中栏提供面包屑、搜索、新建目录、上传、批量操作和文件列表；右栏提供元数据、S3 信息、发布引用、当月下载量、费用概览和操作。切换项目时取消过期请求、清除选中项并刷新中右栏，上传队列仍绑定原项目。文件详情若无费用权限，仅显示文件信息。

请求在组件作用域呈现 loading、无数据、无匹配项及脱敏错误；超时保留输入、提供重试与 requestId。列表分页、树按需加载；表单提交期间禁用重复操作。认证只交给平台 API，S3 分片 PUT 不附平台 Bearer。回收、取消上传、下线、替换已发布版本及冻结均展示具体影响并确认。
