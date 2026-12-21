<template>
  <section class="storage-page">
    <header class="page-heading">
      <div><p class="eyebrow">AWS / 存储目标</p><h2>存储配置</h2><p>凭证只写入服务端加密存储，页面不会读取或保留密钥。</p></div>
      <div class="heading-actions"><router-link to="/aws/permissions">AWS 权限配置指南</router-link><el-button v-hasPermi="['aws:storage:add']" type="primary" icon="Plus" @click="openCreate">新增存储</el-button></div>
    </header>
    <el-alert title="验证分为三个阶段" description="测试配置 → 只读验证成功；保存项目 / 轮换凭证 → 存储能力验证成功；实际上传并通过完整性校验 → 文件可用，最后下载核对。下表显示最近一次验证操作的结果，再次只读测试会显示只读结果，不会自动继续上传验证。" type="info" :closable="false"/>
    <el-table v-loading="loading" :data="rows" row-key="id">
      <el-table-column label="名称" prop="name" min-width="150" />
      <el-table-column label="目标" min-width="250"><template #default="{ row }"><strong>{{ row.bucket }}</strong><small>{{ row.region }} · {{ row.endpoint || 'AWS 默认端点' }}</small></template></el-table-column>
      <el-table-column label="凭证" width="105"><template #default="{ row }"><el-tag :type="row.credentialsConfigured ? 'success' : 'warning'">{{ row.credentialsConfigured ? '已配置' : '未配置' }}</el-tag></template></el-table-column>
      <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag :type="row.status === 'ENABLED' ? 'success' : 'info'">{{ row.status === 'ENABLED' ? '启用' : '停用' }}</el-tag></template></el-table-column>
      <el-table-column label="最近验证" min-width="250"><template #default="{ row }">{{ row.lastTestTime ? formatDate(row.lastTestTime) : '尚未验证' }}<small><strong>{{ storageVerificationState(row).label }}</strong></small><small>{{ storageVerificationState(row).description }}</small></template></el-table-column>
      <el-table-column label="操作" width="300" fixed="right"><template #default="{ row }">
        <el-button v-hasPermi="['aws:storage:test']" link type="primary" :loading="testingId===row.id" :disabled="testingId!==undefined&&testingId!==row.id" @click="testConnection(row)">测试配置</el-button>
        <el-button v-hasPermi="['aws:storage:edit']" link type="primary" @click="openEdit(row)">编辑</el-button>
        <el-button v-hasPermi="['aws:storage:remove']" link type="danger" :disabled="deleting" @click="remove(row)">删除</el-button>
      </template></el-table-column>
    </el-table>
    <pagination v-show="total > 0" v-model:page="query.page" v-model:limit="query.pageSize" :total="total" @pagination="load" />
    <el-drawer v-model="diagnosticsOpen" title="AWS 配置测试" size="min(650px, 100vw)"><StorageDiagnostics v-if="diagnosticConfig" :config="diagnosticConfig" :report="diagnosticReport" :busy="testingId!==undefined" :error="diagnosticError" :cleaning="cleaning" @cleanup="cleanupProbe(diagnosticConfig)" /></el-drawer>

    <el-dialog v-model="dialog" :title="editing ? '编辑存储配置' : '新增存储配置'" width="650px">
      <el-alert v-if="editing?.destinationLocked" title="该目标已承载项目或文件，Region、Bucket 与端点不可修改" type="warning" :closable="false" />
      <el-form ref="formRef" :model="form" :rules="rules" label-width="110px">
        <el-form-item label="配置名称" prop="name"><el-input v-model="form.name" /></el-form-item>
        <el-form-item label="Region" prop="region"><el-input v-model="form.region" :disabled="editing?.destinationLocked" placeholder="ap-southeast-1" /></el-form-item>
        <el-form-item label="Bucket" prop="bucket"><el-input v-model="form.bucket" :disabled="editing?.destinationLocked" /></el-form-item>
        <el-form-item label="自定义端点"><el-input v-model="form.endpoint" :disabled="editing?.destinationLocked" placeholder="留空使用 AWS 默认端点" /></el-form-item>
        <el-form-item label="KMS Key"><el-input v-model="form.kmsKeyId" :disabled="editing?.destinationLocked" /></el-form-item>
        <el-form-item label="访问密钥" prop="accessKey"><el-input v-model="form.accessKey" autocomplete="off" :placeholder="editing?.credentialsConfigured ? '已配置；留空保持不变' : 'Access Key'" /></el-form-item>
        <el-form-item label="密钥" prop="secretKey"><el-input v-model="form.secretKey" type="password" show-password autocomplete="new-password" :placeholder="editing?.credentialsConfigured ? '已配置；留空保持不变' : 'Secret Key'" /></el-form-item>
        <el-form-item label="连接选项"><el-checkbox v-model="form.pathStyleAccess" :disabled="editing?.destinationLocked">Path-style</el-checkbox></el-form-item>
        <el-form-item v-if="editing" label="凭证轮换"><el-checkbox v-model="cleanupRecovery" :disabled="!form.accessKey||!form.secretKey">使用新凭证重新验证历史清理权限</el-checkbox><small>仅在同时填写新 Access Key 和 Secret Key 后可明确启用</small></el-form-item>
        <el-form-item label="状态"><el-radio-group v-model="form.status"><el-radio value="ENABLED">启用</el-radio><el-radio value="DISABLED" :disabled="editing ? !editing.disableAllowed : false">停用</el-radio></el-radio-group></el-form-item>
      </el-form>
      <template #footer><el-button @click="dialog=false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存配置</el-button></template>
    </el-dialog>
  </section>
</template>
<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { cleanupStorageProbe, listStorageConfigs, getStorageDeletionImpact, removeStorageConfig, saveStorageConfig, diagnoseStorageConfig, validCredentialPair, type StorageDiagnosticsResult } from '@/api/aws/storage'
import type { AwsStorageConfig, StorageConfigInput } from '@/types/aws'
import StorageDiagnostics from './StorageDiagnostics.vue'
import {storageVerificationState} from './verification'

const loading=ref(false), saving=ref(false), dialog=ref(false), total=ref(0), cleanupRecovery=ref(false)
const rows=ref<AwsStorageConfig[]>([]), editing=ref<AwsStorageConfig>()
const formRef=ref<FormInstance>(), query=reactive({page:1,pageSize:20})
const blank=():StorageConfigInput=>({name:'',region:'',bucket:'',provider:'AWS_S3',endpoint:'',kmsKeyId:'',pathStyleAccess:false,status:'ENABLED',accessKey:'',secretKey:''})
const form=ref<StorageConfigInput>(blank())
const diagnosticsOpen=ref(false),diagnosticConfig=ref<AwsStorageConfig>(),diagnosticReport=ref<StorageDiagnosticsResult>(),diagnosticError=ref(''),testingId=ref<number>(),cleaning=ref(false)
const credentialRule=(_rule:unknown,_value:unknown,callback:(error?:Error)=>void)=>validCredentialPair(form.value,editing.value)?callback():callback(new Error(editing.value?'访问密钥与密钥必须同时填写或同时留空':'创建存储配置必须填写访问密钥与密钥'))
const rules:FormRules={name:[{required:true,message:'请输入配置名称'}],region:[{required:true,message:'请输入 Region'}],bucket:[{required:true,message:'请输入 Bucket'}],accessKey:[{validator:credentialRule,trigger:'blur'}],secretKey:[{validator:credentialRule,trigger:'blur'}]}
async function load(){loading.value=true;try{const r=await listStorageConfigs(query);rows.value=r.data.items;total.value=r.data.total}finally{loading.value=false}}
function openCreate(){editing.value=undefined;cleanupRecovery.value=false;form.value=blank();dialog.value=true}
function openEdit(row:AwsStorageConfig){editing.value=row;cleanupRecovery.value=false;form.value={name:row.name,region:row.region,bucket:row.bucket,provider:'AWS_S3',endpoint:row.endpoint||'',kmsKeyId:row.kmsKeyId||'',pathStyleAccess:row.pathStyleAccess,status:row.status,accessKey:'',secretKey:''};dialog.value=true}
async function save(){if(!await formRef.value?.validate().catch(()=>false))return;saving.value=true;try{await saveStorageConfig(editing.value,form.value,cleanupRecovery.value);form.value=blank();cleanupRecovery.value=false;ElMessage.success('存储配置已保存');dialog.value=false;await load()}finally{saving.value=false}}
async function testConnection(row:AwsStorageConfig){if(testingId.value!==undefined)return;diagnosticConfig.value=row;diagnosticReport.value=undefined;diagnosticError.value='';diagnosticsOpen.value=true;testingId.value=row.id;try{diagnosticReport.value=(await diagnoseStorageConfig(row.id)).data;await load()}catch(e){diagnosticError.value=e instanceof Error?e.message:'无法取得诊断结果，请检查后端服务并重试'}finally{testingId.value=undefined}}
async function cleanupProbe(row:AwsStorageConfig){try{await ElMessageBox.confirm('仅清理已记录的历史探针，可能删除探针的指定版本。是否继续？','历史探针维护',{type:'warning'});}catch{return}cleaning.value=true;try{const r=await cleanupStorageProbe(row.id);if(r.data.success)ElMessage.success('探针清理完成');else ElMessage.warning(r.data.message);await load();const updated=rows.value.find(x=>x.id===row.id);if(updated&&diagnosticReport.value)diagnosticReport.value={...diagnosticReport.value,cleanupPending:updated.cleanupPending}}finally{cleaning.value=false}}
const deleting=ref(false)
async function remove(row:AwsStorageConfig){
  if(deleting.value)return
  deleting.value=true
  try{
    const {data: impact}=await getStorageDeletionImpact(row.id)
    try{
      await ElMessageBox.confirm(
        `永久删除「${row.name}」及关联的 ${impact.projects} 个项目、${impact.folders} 个目录、${impact.files} 条文件记录、${impact.releases} 条版本记录和 ${impact.bills} 条账单？已发布版本会从客户端撤下。S3 桶和对象会保留。`,
        '删除存储配置及关联数据',
        {type:'warning',confirmButtonText:'永久删除数据库记录'}
      )
    }catch(error){if(error==='cancel'||error==='close')return;throw error}
    await removeStorageConfig(row.id)
    ElMessage.success('存储配置及关联数据库记录已删除')
    if(rows.value.length===1&&query.page>1)query.page--
    await load()
  }finally{deleting.value=false}
}
const formatDate=(value:string)=>new Intl.DateTimeFormat('zh-CN',{dateStyle:'medium',timeStyle:'short'}).format(new Date(value))
onMounted(load)
</script>
<style scoped>
.heading-actions{display:flex;align-items:center;gap:20px}.heading-actions a{font-size:13px;color:#2563eb;text-decoration:none}.storage-page{padding:4px}.page-heading{display:flex;justify-content:space-between;align-items:flex-start;margin-bottom:24px}.page-heading h2{margin:2px 0 6px;color:#14213d}.page-heading p{margin:0;color:#64748b;font-size:13px}.eyebrow{color:#2563eb!important;font-weight:700;letter-spacing:.08em}small{display:block;color:#718096;margin-top:4px}.el-alert{margin-bottom:18px}
</style>
