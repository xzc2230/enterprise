<template>
  <section class="permission-guide">
    <header class="guide-heading"><div><p class="eyebrow">AWS / 配置指南</p><h2>AWS 权限配置指南</h2><p>按当前项目生成配置，沿上传、校验、下载和清理流程定位权限。</p></div><el-button @click="router.push('/aws/storage')">返回存储配置</el-button></header>
    <el-alert title="只读测试通过 ≠ 完整上传流程通过" description="测试只执行桶访问、身份核对和版本目录读取。上传/删除、桶保护规则、KMS 和浏览器 CORS 仍须按下方步骤配置；迁移与历史 Batch 所需的角色权限也须保留，并实际上传和下载验证。" type="info" :closable="false" />
    <div class="guide-layout">
      <nav aria-label="指南章节"><a href="#parameters">配置参数</a><a href="#console">AWS 控制台步骤</a><a href="#policies">复制 JSON 配置</a><a v-for="item in permissionGroups" :key="item.id" :href="`#${item.id}`">{{item.title}}</a><a href="#errors">常见失败定位</a></nav>
      <main>
        <section id="parameters" class="guide-section"><h3>配置参数</h3><p>这些参数只用于生成 JSON，不会修改 AWS。不要在这里输入 Access Key 或 Secret Key。</p>
          <el-form label-position="top" class="parameter-grid">
            <el-form-item label="AWS 账号 ID"><el-input v-model="form.accountId" placeholder="12 位数字" :disabled="identifying" @input="generatePrincipal" /><small>标识整个 AWS 账号的 12 位数字，不是 Access Key、IAM 用户名、邮箱或桶名。控制台右上角账号菜单 → 账号 ID；也可运行下方 STS 命令读取 Account。</small></el-form-item>
            <el-form-item label="Region"><el-input v-model="form.region" placeholder="ap-southeast-1" :disabled="identifying" @input="generatePrincipal" /></el-form-item>
            <el-form-item label="Bucket"><el-input v-model="form.bucket" placeholder="桶名称，不含 s3://" /></el-form-item>
            <el-form-item label="校验角色名称 / 路径"><el-input v-model="form.roleName" /><small>须与服务端使用的校验角色名称一致。</small></el-form-item>
            <el-form-item label="应用 IAM 用户名 / 路径" class="wide"><el-input v-model="iamUserName" placeholder="例如 zechu 或 team/app-user；不是 Access Key" :disabled="identifying" @input="generatePrincipal" /><small>自动识别时来自当前已保存凭证的真实用户；手动填写时在 IAM → 用户 → 应用用户摘要核对名称和路径。</small></el-form-item>
            <el-form-item label="应用主体 ARN（Access Key 实际所属用户）" class="wide"><el-input v-model="form.principalArn" readonly placeholder="自动识别，或填写账号 ID 和上方 IAM 用户名后生成" /><small>ARN = arn:aws:iam::账号ID:user/用户名或路径。不能仅凭账号 ID 或桶名推断真实用户。请勿沿用已更换密钥的旧用户名。</small><el-tag :type="identityVerified?'success':'info'">{{identityVerified?'已通过当前凭证的 AWS STS 身份核验':'根据填写信息生成，未通过 AWS 身份核验'}}</el-tag><el-button v-if="configurationId&&auth.hasPermission('aws:storage:test')" link type="primary" :loading="identifying" @click="identify">重新识别当前凭证身份</el-button><small v-if="identityNotice">{{identityNotice}}</small></el-form-item>
            <el-form-item label="项目完整前缀（每行一个）"><el-input v-model="form.prefixes" type="textarea" :rows="3" placeholder="merchant/商户号/project/项目编码" /><small>填写需要此角色维护的全部项目；不带桶名和通配符。使用历史目录迁移时也要覆盖原有清理目录。</small></el-form-item>
            <el-form-item label="前端来源（每行一个）"><el-input v-model="form.origins" type="textarea" :rows="3" placeholder="http://127.0.0.1:5173" /><small>协议、域名、端口须与浏览器地址一致，不含路径。</small></el-form-item>
            <el-form-item label="KMS Key ARN（选填）" class="wide"><el-input v-model="form.kmsKeyArn" placeholder="未启用 SSE-KMS 时留空" /></el-form-item>
          </el-form><div class="account-help"><strong>从哪里获取账号 ID 和 ARN？</strong><p>方式一：AWS 控制台右上角点击账号名称，复制 12 位账号 ID；IAM → 用户 → 当前应用用户 → 摘要中复制 ARN。确认你查看的是实际 Access Key 所属账号和用户。</p><p>方式二：在已经配置正确应用凭证的 AWS CLI / CloudShell 中执行：</p><pre><code>aws sts get-caller-identity</code></pre><p>返回的 Account 就是账号 ID，Arn 就是当前 CLI 身份的 ARN。CloudShell 常使用控制台登录角色，可能与应用 Access Key 不同；本页自动识别使用服务端保存的应用凭证，因此更适合直接生成桶策略。查询失败时请手动核对，页面不会猜测用户名。</p><a href="https://docs.aws.amazon.com/accounts/latest/reference/manage-acct-identifiers.html" target="_blank" rel="noopener noreferrer">AWS 官方：查看账号标识 →</a></div><el-alert v-if="validationError&&!identifying" :title="validationError" type="warning" :closable="false" />
        </section>
        <section id="console" class="guide-section"><h3>AWS 控制台操作步骤</h3>
          <ol class="console-steps">
            <li><strong>核对应用身份与桶</strong><p>切换到上方账号和 Region。在 IAM → 用户中确认 Access Key 所属用户及其 ARN；在 S3 → 桶中确认桶名。推荐在“权限 → 对象所有权”使用 Bucket owner enforced；保留阻止公开访问。</p></li>
            <li><strong>创建校验角色</strong><p>IAM → 角色 → 创建角色 → 自定义信任策略，粘贴“角色信任策略”JSON。角色名填写上方校验角色名称；已有角色则打开“信任关系 → 编辑信任策略”。保存后在“权限 → 添加权限 → 创建内联策略 → JSON”粘贴“校验角色权限”。</p></li>
            <li><strong>配置应用运行权限</strong><p>IAM → 应用用户 → 权限 → 添加权限 → 创建内联策略 → JSON，粘贴“应用运行策略”。iam:PassRole 仅授予上方指定角色。创建角色、写入用户策略和编辑桶配置由管理员操作，应用运行密钥不需要 iam:CreateRole、iam:PutRolePolicy 或 s3:PutBucketPolicy。</p></li>
            <li><strong>合并桶保护规则</strong><p>S3 → 对应桶 → 权限 → 桶策略 → 编辑。将“桶策略”中的 Statement 合并到已有策略，检查 Sid 不重复，保留原有规则。对象目录只允许应用主体写入；校验目录允许应用和校验角色写入；报告目录只允许校验角色写入。</p></li>
            <li><strong>配置版本控制和 CORS</strong><p>S3 → 桶 → 属性 → 桶版本控制，推荐启用。权限 → 跨源资源共享（CORS）→ 编辑，合并所需来源和下方 CORS JSON。ETag 必须暴露给浏览器；无需为本应用的直传加入 POST、DELETE 或公开桶访问。</p></li>
            <li><strong>若使用 KMS，合并密钥策略</strong><p>KMS → 客户管理的密钥 → 对应 Key → 密钥策略。将生成的“KMS Key policy Statement”合并进去，保留管理员与原有语句；同步将应用/角色 IAM 策略中的 KMS 权限限定到该 Key ARN。只有加密报告时校验角色才需要 GenerateDataKey。</p></li>
            <li><strong>验证完整流程</strong><p>返回存储配置点击“测试配置”。只读三项通过后，在文件中心上传一个小文件，浏览器 Network 检查 S3 PUT 成功且能读取 ETag；等待后台校验完成，确认状态变为可用，再下载核对内容。上传 100% 表示传输完成，仍需等待确认与完整性校验。所有大小的新上传在原生完整摘要不可用时，通过限定版本的 GET 流式计算 SHA-256；超过 8 MiB 的文件执行后台流式校验，可在列表查看校验百分比和已等待时间。迁移与历史 Batch 所需的任务、角色与报告权限仍须保留。</p></li>
          </ol>
        </section>
        <section id="policies" class="guide-section"><h3>复制 JSON 配置</h3><p>先填写并核对参数。此处生成的是当前项目运行所需权限集合，不是管理员策略；CreateJob 的 Resource 使用 *，其余尽量限制到桶、目录、角色或密钥。</p>
          <el-tabs v-if="generated" v-model="activePolicy" type="border-card"><el-tab-pane v-for="entry in jsonPolicies" :key="entry.id" :label="entry.label" :name="entry.id"><div class="json-toolbar"><span>{{entry.note}}</span><el-button @click="copy(entry.text)">复制 JSON</el-button></div><pre><code>{{entry.text}}</code></pre></el-tab-pane></el-tabs>
          <el-empty v-else description="填写上方参数后生成可复制的 JSON" />
        </section>
        <section v-for="item in permissionGroups" :id="item.id" :key="item.id" class="guide-section permission-group"><h3>{{item.title}}</h3><code>{{item.actions}}</code><p>{{item.why}}</p><small>配置位置：{{item.where}}</small></section>
        <section id="errors" class="guide-section"><h3>根据失败位置排查</h3><dl><dt>HeadBucket / ListObjectVersions 返回 403</dt><dd>检查报告里的 Action 和桶 ARN。已有 Allow 仍可能被桶策略 Deny、权限边界、组织 SCP、VPC 端点策略或账号不匹配阻止；不能只重复追加 Allow。</dd><dt>STS / InvalidAccessKeyId / SignatureDoesNotMatch</dt><dd>核对密钥是否成对且有效、服务器时钟、签名区域和代理；GetCallerIdentity 不需要新增 IAM Allow。</dd><dt>浏览器 OPTIONS / PUT 失败或拿不到 ETag</dt><dd>按当前 Origin 检查 CORS，确认 PUT 和 ETag；S3 的 AccessDenied XML 则继续核对 PutObject、预签名过期、桶策略及 KMS。</dd><dt>上传完成后长期未可用</dt><dd>先查看上传进度中的校验方式。新上传的流式校验需检查精确版本的 GetObjectVersion、KMS 解密、对象版本和服务端校验日志。迁移与历史 Batch 问题还需检查 CreateJob、DescribeJob、PassRole、角色信任、角色对对象和 manifest 的读取、reports 写入，以及桶策略中的实际应用 ARN。校验较慢不代表失败，请等待或刷新查看；持续未完成时联系管理员。</dd><dt>CLEANUP_PENDING / CLEANUP_TOMBSTONE</dt><dd>在测试报告里展开历史探针维护。核对 ListBucketVersions、GetObjectVersion、DeleteObjectVersion、分片查询与中止权限。最终确认窗口未结束时应等待后重试，避免重复创建探针；不可直接删除数据库里的清理证据。</dd></dl></section>
        <footer class="references"><strong>AWS 官方参考</strong><a href="https://docs.aws.amazon.com/AmazonS3/latest/API/API_HeadBucket.html" target="_blank" rel="noopener noreferrer">HeadBucket 与 403</a><a href="https://docs.aws.amazon.com/AmazonS3/latest/userguide/batch-ops-iam-role-policies.html" target="_blank" rel="noopener noreferrer">Batch Operations 角色权限</a><a href="https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-with-s3-policy-actions.html" target="_blank" rel="noopener noreferrer">S3 API 与 IAM Action</a><a href="https://docs.aws.amazon.com/AmazonS3/latest/userguide/ManageCorsUsing.html" target="_blank" rel="noopener noreferrer">CORS 配置</a><a href="https://docs.aws.amazon.com/STS/latest/APIReference/API_GetCallerIdentity.html" target="_blank" rel="noopener noreferrer">GetCallerIdentity</a></footer>
      </main>
    </div>
  </section>
</template>
<script setup lang="ts">
import {computed,onMounted,reactive,ref} from 'vue'
import {useRoute,useRouter} from 'vue-router'
import {ElMessage} from 'element-plus'
import {getStorageConfig,getStorageIdentity} from '@/api/aws/storage'
import {listProjects} from '@/api/aws/project'
import {useAuthStore} from '@/stores/auth'
import {buildPermissionGuide,permissionGroups} from './permissions'
const route=useRoute(),router=useRouter(),auth=useAuthStore(),activePolicy=ref('runtime')
const iamUserName=ref(''),identifying=ref(false),identityVerified=ref(false),identityNotice=ref('')
const configurationId=computed(()=>{const id=Number(route.query.configId);return Number.isSafeInteger(id)&&id>0?id:undefined})
const form=reactive({accountId:'',region:'ap-southeast-1',bucket:'',principalArn:'',roleName:'AwsFileCenterBatchChecksum',prefixes:'',origins:window.location.origin,kmsKeyArn:''})
const calculation=computed(()=>{try{return {value:buildPermissionGuide(form),error:''}}catch(e){return {value:null,error:e instanceof Error?e.message:'请检查参数'}}})
const generated=computed(()=>calculation.value.value),validationError=computed(()=>calculation.value.error)
const jsonPolicies=computed(()=>{const p=generated.value;if(!p)return[];return [
  {id:'runtime',label:'应用运行策略',note:'IAM 应用身份的内联策略',value:p.runtime},
  {id:'trust',label:'角色信任策略',note:'IAM 校验角色的信任关系',value:p.trust},
  {id:'batch',label:'校验角色权限',note:'IAM 校验角色的权限策略',value:p.batch},
  {id:'bucket',label:'桶策略',note:'合并 Statement，保留已有策略和管理员访问',value:p.bucket},
  {id:'cors',label:'CORS',note:'S3 桶权限 → CORS；合并已有合法来源',value:p.cors},
  ...(p.kms?[{id:'kms',label:'KMS Key policy Statement',note:'仅合并这个 Statement，保留原有管理员策略',value:p.kms}]:[])
].map(x=>({...x,text:JSON.stringify(x.value,null,2)}))})
async function copy(text:string){try{await navigator.clipboard.writeText(text);ElMessage.success('JSON 已复制')}catch{ElMessage.warning('未能访问剪贴板，请手动选择 JSON 复制')}}
function generatePrincipal(){identityVerified.value=false;identityNotice.value='手动生成的 ARN 请与实际应用密钥所属用户核对。';const partition=form.region.startsWith('cn-')?'aws-cn':form.region.startsWith('us-gov-')?'aws-us-gov':'aws';form.principalArn=/^\d{12}$/.test(form.accountId)&&/^[A-Za-z0-9_+=,.@/-]+$/.test(iamUserName.value)?`arn:${partition}:iam::${form.accountId}:user/${iamUserName.value}`:''}
async function identify(){const id=configurationId.value;if(!id||identifying.value)return;identifying.value=true;identityVerified.value=false;identityNotice.value='正在通过服务端已保存的凭证调用 AWS STS…';form.principalArn='';iamUserName.value='';try{const r=(await getStorageIdentity(id)).data;form.roleName=r.roleName;if(r.success&&r.accountId&&r.principalArn){form.accountId=r.accountId;form.principalArn=r.principalArn;iamUserName.value=r.principalArn.split(':user/')[1]||'';identityVerified.value=true;identityNotice.value='已自动填入当前存储凭证的真实账号和 IAM 用户 ARN，不会读取或展示密钥。'}else identityNotice.value=`身份识别未完成（${r.errorCode||'UNKNOWN'}）。可重新测试配置，或核对账号 ID 与 IAM 用户后手动生成。`}catch{identityNotice.value='无法取得当前凭证身份，请检查后端和权限；也可手动填写账号 ID 与 IAM 用户名生成。'}finally{identifying.value=false}}
async function loadProjectPrefixes(id:number){try{const roots:string[]=[];let page=1,total=1;while((page-1)*200<total){const projects=await listProjects({page,pageSize:200});total=projects.data.total;roots.push(...projects.data.items.filter(p=>p.storageConfigId===id).map(p=>`merchant/${p.merchantNo}/project/${p.projectCode}`));if(!projects.data.items.length)break;page++}if(!form.prefixes)form.prefixes=[...new Set(roots)].join('\n')}catch{ElMessage.warning('未能读取项目目录，请手动补充完整前缀')}}
onMounted(async()=>{const id=configurationId.value;if(!id)return;try{const r=await getStorageConfig(id);Object.assign(form,{accountId:r.data.accountId||'',bucket:r.data.bucket,region:r.data.region,kmsKeyArn:r.data.kmsKeyId||''});const work:Promise<void>[]=[];if(auth.hasPermission('aws:storage:test'))work.push(identify());else identityNotice.value='当前登录账号没有存储测试权限，请手动填写账号 ID 和 IAM 用户名。';if(auth.hasPermission('aws:project:list'))work.push(loadProjectPrefixes(id));await Promise.allSettled(work)}catch{ElMessage.warning('未能读取配置，可手动填写参数')}})
</script>
<style scoped>
.account-help{background:#f3f6fa;padding:16px;border-radius:6px;margin-bottom:18px}.permission-guide{max-width:1380px;margin:auto;color:#24364b}.guide-heading{display:flex;justify-content:space-between;gap:20px;align-items:flex-start;margin-bottom:22px}.eyebrow{font-size:12px;color:#2563eb;font-weight:700;letter-spacing:.08em}h2{font-size:26px;margin:6px 0}p{line-height:1.7;color:#64748b;font-size:14px}h3{font-size:18px;margin:0 0 15px}.guide-layout{display:grid;grid-template-columns:210px minmax(0,1fr);gap:30px;margin-top:26px}nav{position:sticky;top:20px;align-self:start;display:flex;flex-direction:column;border-left:2px solid #dce4ef;padding-left:17px;gap:15px;font-size:13px}a{color:#255d9b;text-decoration:none}a:hover{text-decoration:underline}main{min-width:0}.guide-section{scroll-margin-top:22px;border:1px solid #e2e8f0;border-radius:8px;padding:24px;margin-bottom:22px;background:#fff}.parameter-grid{display:grid;grid-template-columns:1fr 1fr;gap:0 20px}.wide{grid-column:1/-1}small{display:block;line-height:1.6;color:#718096;font-size:12px;margin-top:5px}.console-steps{padding-left:23px}.console-steps li{padding-left:8px;margin:20px 0}.console-steps strong{color:#17395e}.json-toolbar{display:flex;align-items:center;justify-content:space-between;gap:14px;font-size:12px;color:#64748b;margin-bottom:12px}pre{padding:18px;max-height:520px;overflow:auto;background:#f3f6fa;border:1px solid #dce4ef;border-radius:6px;font-size:12px;line-height:1.65;white-space:pre;tab-size:2}code{font-family:Consolas,monospace}.permission-group>code{display:block;padding:12px;background:#f3f6fa;line-height:1.8;font-size:12px;overflow-wrap:anywhere}.references{padding:12px 0 28px;display:flex;gap:16px;flex-wrap:wrap;font-size:12px}dt{font-weight:600;margin-top:18px;font-size:14px}dd{margin:8px 0 20px;color:#64748b;font-size:13px;line-height:1.8}@media(max-width:850px){.guide-layout{grid-template-columns:1fr}nav{position:static;flex-direction:row;flex-wrap:wrap;gap:12px}.parameter-grid{grid-template-columns:1fr}.guide-section{padding:17px}.guide-heading{flex-direction:column}}
</style>
