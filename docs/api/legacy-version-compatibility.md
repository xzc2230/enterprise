# 原版本接口与文件中心统一说明

原上传、版本管理接口现在调用文件中心及发布单服务。文件校验、引用保护、项目授权、回收站和审计逻辑保留；没有回退到全局 S3 上传实现。

## 上传

- `POST /version/upload/package`、`POST /version/upload/hot`：multipart 文件上传。字段 `file`，可传 `projectId`、`folderId`、`merchantNo`、`retryFileId`、`replaceFileId`。多项目时必须明确项目；省略目录只选择该项目唯一活动根目录。可用文件之后才能加入发布单。
- 返回原 `objectKey/url/size/md5`，扩展 `fileId/projectId/status/progress/sha256`，包装为 `code/msg/data`。后台校验时 HTTP 202，`status=UPLOADING`、`url=null`；不得按上传成功立即发布。
- `GET /version/upload/files/{fileId}`：查询自己发起的上传，校验成功后取得下载地址。检查上传任务所属用户及当前项目授权。其他人的上传和撤销项目授权后无法通过该入口取得地址。
- `Idempotency-Key` 在相同参数的重试中保持不变；成功后重复请求返回原文件，后台校验中返回原进度。不同内容使用新键。
- 页面文件中心的直传生命周期使用 `/version/upload/initiate`、`/{uploadId}/parts/sign`、`/{uploadId}/complete`、`/{uploadId}/abort`、`/files/{fileId}/abort`。原 `/api/aws/uploads` 地址保留兼容。大文件仍直接分片上传 S3，所有文件使用现有流式校验。
- 传统 multipart 单次请求仍受原有 512 MB 服务限制；更大文件使用直传生命周期，原有上传策略大小与类型校验继续生效。

## 版本配置与发布

- `GET /version/config/list`：旧 `rows/total/code/msg` 结构，分页 `pageNum/pageSize`；支持项目、商户、平台、渠道、类型及状态筛选。一个商户有多个项目时明确 `projectId`。
- `GET /version/config/{id}`，`POST /version/config`，`PUT /version/config`（请求体含 `id`），`PUT /version/config/{id}/publish`。
- `POST /version/config/{id}/copy` 返回新草稿数字 ID；`POST /version/config/{id}/offline` 下线；`DELETE /version/config/{ids}` 仅删除草稿，保留文件和审计信息。
- 原 `configType`、`fileMd5/fileSize`、`downloadUrl/manifestUrl` 字段保留，支持 `projectId/fileId/files`。`configType` 与扩展 `releaseType` 同传时必须一致；状态保持 `draft/published/offline`。
- 文件 ID 必须属于同一项目且为可用状态。旧地址字段只接受文件中心生成的地址，不主动抓取任意 URL。新页面使用持久文件引用，避免把短期下载地址当作永久文件标识。
- 旧配置 `id` 通过持久映射对应当前发布单，保留历史正整数编号；`releaseId` 是 `/api/aws/releases` 的内部 ID。不得混用。未完成迁移的旧编号会明确拒绝，不会误操作同号的新发布单。
- 原版本页与发布单页共用编辑器。支持上传文件后自动绑定草稿、选择多个可用文件、独立发布已有草稿、复制、下线及删除草稿。

## 权限与客户端

- 原 `version:config:*` 与对应的新权限可进入相应操作；均检查项目授权。发布已有草稿仅需发布权限，不强制具备编辑权限。
- `GET /api/v1/version` 路径、商户/平台/渠道参数和响应字段不变。客户端仍读取该商户的默认发布项目，其他项目发布不会自动替换默认项目。迁移及默认源规则保持原样。
- 新下载地址是有时效的令牌地址，客户端取得版本信息后及时下载。文件目录、存储配置、项目和账单没有旧版对应接口，保持现有 `/api/aws/...` 地址。

## 验证记录

- 后端 58 项单元回归、26 项真实 MySQL/Redis 集成检查通过。
- 前端文件管理、分片上传、版本管理、接口转换和错误提示回归通过，生产构建通过。
- 本地 test02 使用旧接口实测失败重传、幂等重复、图片替换、ZIP 流式校验和下载哈希，并完成隔离渠道的发布、复制、草稿删除及下线。
- 用户批准的专用商户 `compat-e2e-20261203`、项目 #4（配置 #3）完成真实旧上传 → 发布 → `/api/v1/version` → S3 下载哈希比对 → 下线验证，原有商户的默认源未切换。
- 页面已实测保存发布、下线及更新图片下载；文件选择器自动化长时间失效，上传部分使用真实 HTTP 验证，未宣称浏览器选择文件上传成功。
- 页面刷新按 HTML 导航与 API 请求分流；生产 Nginx 仅为旧 multipart 两个上传地址保留 512 MB 限额，其他管理请求仍使用原小请求限制。配置语法已验证。
- 后续已修复原 `test/guiyin` 的版本控制和本地 CORS 配置，并通过旧接口完成真实上传、发布、客户端下载及下线验证；详见 [guiyin 修复记录](../operations/2026-12-03-guiyin-upload-repair.md)。原完整性保护保持生效。
