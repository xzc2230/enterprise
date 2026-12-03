export interface PermissionGuideInput {accountId:string;region:string;bucket:string;principalArn:string;roleName:string;prefixes:string;origins:string;kmsKeyArn:string}
type Statement={Sid?:string;Effect:string;Action:string|string[];Resource:string|string[]}
const policy=(Statement:Statement[])=>({Version:'2012-10-17',Statement})
const mutations=['s3:PutObject','s3:DeleteObject','s3:DeleteObjectVersion','s3:AbortMultipartUpload','s3:ReplicateObject','s3:ReplicateDelete','s3:RestoreObject']
export function buildPermissionGuide(input:PermissionGuideInput){
  const {accountId,region,bucket,principalArn,roleName,kmsKeyArn}=input
  const partition=region.startsWith('cn-')?'aws-cn':region.startsWith('us-gov-')?'aws-us-gov':'aws'
  if(!/^\d{12}$/.test(accountId))throw new Error('请输入 12 位 AWS 账号 ID')
  if(!/^[a-z]{2}(?:-[a-z]+)+-\d+$/.test(region))throw new Error('请输入正确的 AWS Region')
  if(!/^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$/.test(bucket)||bucket.includes('..'))throw new Error('请输入正确的 Bucket 名称')
  if(!new RegExp(`^arn:${partition}:iam::${accountId}:user/[A-Za-z0-9_+=,.@/-]+$`).test(principalArn))throw new Error('应用主体须为该账号的 IAM 用户 ARN，且不能含通配符')
  if(!/^[A-Za-z0-9_+=,.@/-]{1,512}$/.test(roleName)||roleName.startsWith('/')||roleName.endsWith('/'))throw new Error('请输入正确的校验角色名称或路径')
  const prefixes=[...new Set(input.prefixes.split('\n').map(x=>x.trim().replace(/\/$/,'')).filter(Boolean))]
  if(!prefixes.length||prefixes.some(p=>p.startsWith('/')||p.split('/').some(x=>!x||x==='.'||x==='..')||/[\\*?\x00-\x1f$]/.test(p)))throw new Error('请输入项目完整前缀，每行一个，不要包含通配符或相对路径')
  const origins=[...new Set(input.origins.split('\n').map(x=>x.trim()).filter(Boolean))]
  if(!origins.length||origins.some(o=>{try{const url=new URL(o);return !['http:','https:'].includes(url.protocol)||url.origin!==o}catch{return true}}))throw new Error('请输入准确的前端来源，例如 http://127.0.0.1:5173，每行一个，不带路径')
  const bucketArn=`arn:${partition}:s3:::${bucket}`,roleArn=`arn:${partition}:iam::${accountId}:role/${roleName}`
  const runtime=policy([
    {Sid:'BucketReadAndInventory',Effect:'Allow',Action:['s3:ListBucket','s3:ListBucketVersions','s3:ListBucketMultipartUploads','s3:GetBucketVersioning','s3:GetBucketPolicy','s3:GetBucketOwnershipControls','s3:GetBucketAcl'],Resource:bucketArn},
    {Sid:'ProjectObjects',Effect:'Allow',Action:['s3:PutObject','s3:GetObject','s3:GetObjectVersion','s3:DeleteObject','s3:DeleteObjectVersion','s3:AbortMultipartUpload','s3:ListMultipartUploadParts','s3:GetObjectAcl','s3:GetObjectVersionAcl'],Resource:[...prefixes.map(p=>`${bucketArn}/${p}/*`),`${bucketArn}/.file-center/credential-check/*`]},
    {Sid:'CreateChecksumJobs',Effect:'Allow',Action:'s3:CreateJob',Resource:'*'},
    {Sid:'ReadChecksumJobs',Effect:'Allow',Action:'s3:DescribeJob',Resource:`arn:${partition}:s3:${region}:${accountId}:job/*`},
    {Sid:'PassChecksumRole',Effect:'Allow',Action:'iam:PassRole',Resource:roleArn}
  ])
  const batch=policy([
    {Sid:'ReadProjectObjects',Effect:'Allow',Action:['s3:GetObject','s3:GetObjectVersion','s3:RestoreObject'],Resource:prefixes.map(p=>`${bucketArn}/${p}/objects/*`)},
    {Sid:'ReadChecksumManifest',Effect:'Allow',Action:['s3:GetObject','s3:GetObjectVersion'],Resource:prefixes.map(p=>`${bucketArn}/${p}/.checksums/*`)},
    {Sid:'WriteChecksumReport',Effect:'Allow',Action:'s3:PutObject',Resource:prefixes.map(p=>`${bucketArn}/${p}/.checksums/*/reports/*`)}
  ])
  if(kmsKeyArn){
    if(!new RegExp(`^arn:${partition}:kms:${region}:${accountId}:key/[A-Za-z0-9-]+$`).test(kmsKeyArn))throw new Error('KMS Key ARN 的账号、区域必须匹配，不要填 Alias')
    runtime.Statement.push({Sid:'UseSelectedKmsKey',Effect:'Allow',Action:['kms:GenerateDataKey','kms:Decrypt'],Resource:kmsKeyArn})
    batch.Statement.push({Sid:'UseSelectedKmsKey',Effect:'Allow',Action:['kms:Decrypt','kms:GenerateDataKey'],Resource:kmsKeyArn})
  }
  const trust={Version:'2012-10-17',Statement:[{Effect:'Allow',Principal:{Service:'batchoperations.s3.amazonaws.com'},Action:'sts:AssumeRole',Condition:{StringEquals:{'aws:SourceAccount':accountId}}}]}
  const bucketPolicy={Version:'2012-10-17',Statement:[
    {Sid:'ProtectProjectObjects',Effect:'Deny',Principal:'*',Action:mutations,Resource:prefixes.flatMap(p=>[`${bucketArn}/${p}/objects/*`,`${bucketArn}/${p}/.file-center/published/*`]),Condition:{ArnNotEquals:{'aws:PrincipalArn':principalArn as string|string[]}}},
    {Sid:'ProtectChecksumNamespace',Effect:'Deny',Principal:'*',Action:mutations,Resource:prefixes.map(p=>`${bucketArn}/${p}/.checksums/*`),Condition:{ArnNotEquals:{'aws:PrincipalArn':[principalArn,roleArn] as string|string[]}}},
    {Sid:'ProtectChecksumReports',Effect:'Deny',Principal:'*',Action:mutations,Resource:prefixes.map(p=>`${bucketArn}/${p}/.checksums/*/reports/*`),Condition:{ArnNotEquals:{'aws:PrincipalArn':roleArn as string|string[]}}}
  ]}
  const cors=[{AllowedOrigins:origins,AllowedMethods:['GET','PUT','HEAD'],AllowedHeaders:['*'],ExposeHeaders:['ETag','Content-Length','x-amz-version-id','x-amz-request-id'],MaxAgeSeconds:600}]
  const kms= kmsKeyArn ? {Sid:'AllowFileCenterRuntimeAndBatch',Effect:'Allow',Principal:{AWS:[principalArn,roleArn]},Action:['kms:Decrypt','kms:GenerateDataKey'],Resource:'*'} : null
  return {runtime,batch,trust,bucket:bucketPolicy,cors,kms,roleArn,prefixes}
}

export const permissionGroups=[
  {id:'bucket',title:'桶连接与版本目录',actions:'s3:ListBucket、s3:ListBucketVersions',where:'IAM 应用身份 → 权限；S3 → 桶 → 权限 → 桶策略',why:'HeadBucket 与 ListObjectVersions 的实际只读请求。HeadBucket 无法证明写入和下载权限。'},
  {id:'upload',title:'上传、下载与会话恢复',actions:'s3:PutObject、GetObject、GetObjectVersion、ListBucketMultipartUploads、ListMultipartUploadParts、AbortMultipartUpload',where:'IAM → 应用身份 → 应用运行策略',why:'分片初始化、上传和完成使用 s3:PutObject；没有 s3:CreateMultipartUpload 这样的 IAM Action。重试和安全中止还需要分片查询与中止权限。'},
  {id:'cleanup',title:'版本清理与回收站',actions:'s3:DeleteObject、s3:DeleteObjectVersion、ListBucketVersions、GetBucketVersioning',where:'IAM 应用策略的桶 ARN / 对象 ARN，及 S3 桶策略',why:'DeleteObjectVersion 用于精确清理指定版本、历史探针和最终回收；当前只读测试不会执行删除。缺少它不能用普通 DeleteObject 替代。'},
  {id:'batch',title:'服务端完整性校验',actions:'s3:CreateJob、s3:DescribeJob、iam:PassRole；Batch 角色的 GetObject、GetObjectVersion、RestoreObject、PutObject',where:'IAM → 校验角色 → 权限与信任关系；应用身份 → 指定角色的 PassRole',why:'所有大小的新上传在原生完整摘要不可用时，使用精确对象版本 GET 流式校验 SHA-256；超过 8 MiB 时在后台执行。迁移与历史 Batch 仍需要应用创建并查询任务，Batch 角色读原文件和 manifest，写 reports；保留相关权限。角色要信任 batchoperations.s3.amazonaws.com。只读连接测试不创建收费任务，也不会证明 PassRole 或角色信任已正确。'},
  {id:'policy',title:'桶保护规则与对象所有权',actions:'s3:GetBucketPolicy、GetBucketOwnershipControls、GetBucketAcl；ACL 模式下 GetObjectAcl、GetObjectVersionAcl',where:'S3 → 桶 → 权限 → 对象所有权 / 桶策略',why:'本项目会校验 objects、.file-center/published、.checksums 和 reports 的写入主体。推荐 Bucket owner enforced。保护规则中的应用主体必须与 Access Key 的实际主体一致。'},
  {id:'cors',title:'浏览器直传 CORS',actions:'准确的 AllowedOrigins + PUT / GET / HEAD；ExposeHeaders 包含 ETag',where:'S3 → 桶 → 权限 → 跨源资源共享（CORS）',why:'服务端连接正常不代表浏览器能上传。CORS 不是 IAM 权限；浏览器 Network 中 OPTIONS/PUT 失败或读不到 ETag，应核对这里。'},
  {id:'kms',title:'可选 SSE-KMS',actions:'kms:GenerateDataKey、kms:Decrypt；KMS Key policy 也必须允许应用与校验角色',where:'KMS → 客户管理的密钥 → Key policy；IAM 应用与角色策略',why:'应用加密上传需要 GenerateDataKey，读对象/校验需要 Decrypt。若报告也使用默认 KMS 加密，Batch 角色还需要 GenerateDataKey。未启用 KMS 时不要添加这些权限。'}
]
