# test02 校验配置

目标账号：108750423331；区域：ap-southeast-1；桶：hx-towin-test。
项目对象前缀：merchant/local-demo/project/1001002。

当前应用身份是 `arn:aws:iam::108750423331:user/comsofjin-app-user`。
真实尝试创建角色时，AWS 返回 `AccessDenied`（`iam:CreateRole`）。未修改桶策略。
以下配置须由该账号的 AWS 管理员执行。文件不含访问密钥。

在本目录中，使用已登录的 AWS 管理员 CLI 身份执行：

```powershell
aws sts get-caller-identity
aws iam create-role --role-name AwsFileCenterBatchChecksum --assume-role-policy-document file://batch-trust.json
aws iam put-role-policy --role-name AwsFileCenterBatchChecksum --policy-name FileCenterChecksumTest02 --policy-document file://batch-role-policy.json
aws iam put-user-policy --user-name comsofjin-app-user --policy-name FileCenterBatchJobsTest02 --policy-document file://app-batch-policy.json
aws s3api put-bucket-policy --bucket hx-towin-test --expected-bucket-owner 108750423331 --policy file://bucket-policy.json --region ap-southeast-1
```

执行前确认账号正确。如果角色已经存在，先检查其用途和信任关系，保留原有配置并合并所需权限。
诊断时桶没有策略；如果管理员执行时桶已有策略，应将 bucket-policy.json 中两个 Statement 合并进去，不能直接覆盖。

校验角色只读取项目对象及校验清单，并向项目的报告目录写入结果。
桶策略将该项目校验目录的写入限制为应用用户和校验角色，将报告写入限制为校验角色。
配置不更改其他项目目录，不设置公开访问。

这些文件只包含校验所需增量配置。应用现有上传、读取、版本清理权限仍需保留。
`app-runtime-policy.json` 是包含桶读取、上传、版本清理及 Batch 权限的完整应用运行策略，可以作为用户的独立内联策略 `FileCenterRuntimeHxTowinTest` 添加。
`iam:PassRole` 仅限制指定角色 ARN，不添加 `iam:PassedToService` 条件：S3 Batch 的 CreateJob 不填充该上下文键。
管理员配置完成后，重新上传一个测试文件，必须确认分片 PUT 返回 200、后台校验完成、文件状态为 AVAILABLE，并下载验证摘要一致。
