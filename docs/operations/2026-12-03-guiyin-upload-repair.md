# test/guiyin 上传修复记录

## 根因

`test` 项目（#1）绑定存储配置 #1、`guiyin` 桶（us-east-1）。实查版本控制未启用；桶策略也未满足程序对 `objects` 与 `.file-center/published` 前缀的不可变写入保护要求。

调用链为 `S3ObjectGateway.open` → `ReservedPrefixPolicy.require` → `UnprovenVersion` → `UploadJournal.unprovenVersion`，故上传在创建 multipart 会话前进入 `ORIGINAL_VERSION_UNPROVEN / MANUAL_REVIEW`。SHA-256 算法和旧接口字段并非故障原因。

## 配置修复

- 为 `guiyin` 开启版本控制，AWS 已确认 `Enabled`；之后的新对象可取得独立 Version ID，现有代码继续验证和固定该版本。
- 版本控制开启时间：2026-12-03 20:13:23（Asia/Shanghai）。按 AWS 首次开启建议，20:28:24 后再写入测试对象。
- 补齐原本缺失的 CORS：仅允许 `http://127.0.0.1:5173`；GET/PUT/HEAD；请求头 `*`；暴露 `ETag`、`x-amz-version-id`、`x-amz-checksum-sha256`。本地 PUT 预检返回200，未授权来源返回403。
- 保留现有 IAM、桶访问策略、凭证、默认项目与应用校验逻辑。未用数据库标记或代码绕过安全保护。

AWS 参考：[开启版本控制与首次传播等待](https://docs.aws.amazon.com/AmazonS3/latest/userguide/manage-versioning-examples.html)。

## 验证

上传、流式校验与版本证据相关回归65项通过。传播窗口结束后完成真实旧接口全流程15项检查及直传/CORS5项检查。

- 通过 `POST /version/upload/package` 上传9,437,308字节ZIP，文件 #55 属于项目 #1、配置 #1、guiyin，状态 AVAILABLE，校验方式 STREAM_SHA256，已记录非空 S3 Version ID。开始上传后约33.809秒观察到可用。
- 文件中心下载和客户端下载均与本地源文件的大小、SHA-256 一致。
- 通过旧版本接口创建配置 #19（内部发布单 #5），在独立渠道 `guiyin-1203122843` 发布版本1.0.0。原 `GET /api/v1/version` 正常返回该版本、MD5和大小。
- 旧接口下线后，客户端不再返回该更新，之前取得的客户端发布下载令牌返回403。文件仍为可用状态。
- 通过 `/version/upload/initiate` → 分片签名 → 实际S3 PUT → 完成上传验证图片 #56。带本地 Origin 的真实PUT得到正确 CORS 响应并暴露 ETag，文件可用且下载哈希一致。
- 测试只使用独立文件名和渠道，未更换默认项目、原业务渠道或凭证；未修改 IAM 或桶访问策略，也未绕过原有完整性保护。

## 历史失败记录

旧失败任务缺少可信对象版本证据，保留其失败状态与审计。开启版本控制不会把这些历史记录自动变为可用；需要重新选择原本地文件，经重传生成新的可信上传会话。
