<template>
  <section class="project-page">
    <header class="page-heading"><div><p class="eyebrow">AWS / 项目边界</p><h2>项目管理</h2><p>项目决定文件、账单和发布单的隔离边界。</p></div><el-button v-hasPermi="['aws:project:add']" type="primary" icon="Plus" @click="openCreate">新增项目</el-button></header>
    <el-form inline><el-form-item label="商户号"><el-input v-model="query.merchantNo" clearable @keyup.enter="load" /></el-form-item><el-form-item><el-button type="primary" @click="load">查询</el-button></el-form-item></el-form>
    <el-table v-loading="loading" :data="rows">
      <el-table-column label="项目" min-width="190"><template #default="{row}"><strong>{{row.projectName}}</strong><small>{{row.projectCode}}</small></template></el-table-column>
      <el-table-column label="商户号" prop="merchantNo" width="140"/><el-table-column label="存储配置" width="120" prop="storageConfigId"/><el-table-column label="币种" width="90" prop="currency"/>
      <el-table-column label="状态" width="90"><template #default="{row}"><el-tag :type="row.status==='ENABLED'?'success':'info'">{{row.status==='ENABLED'?'启用':'停用'}}</el-tag></template></el-table-column>
      <el-table-column label="存储绑定" width="120"><template #default="{row}">{{row.storageBindingLocked?'已锁定':'可调整'}}</template></el-table-column>
      <el-table-column label="操作" width="200" fixed="right"><template #default="{row}"><el-button v-hasPermi="['aws:project:edit']" link type="primary" @click="openEdit(row)">编辑</el-button><el-button v-hasPermi="['aws:project:edit']" link type="primary" @click="openCurrency(row)">计划币种</el-button><el-button v-hasPermi="['aws:project:remove']" link type="danger" @click="remove(row)">删除</el-button></template></el-table-column>
    </el-table>
    <pagination v-show="total>0" v-model:page="query.page" v-model:limit="query.pageSize" :total="total" @pagination="load"/>
    <el-dialog v-model="dialog" :title="editing?'编辑项目':'新增项目'" width="580px">
      <el-alert title="新增项目或更换存储时会校验目录能力" description="配置的只读测试通过后，新建项目仍需验证写入、读取和探针清理。若提示安全核对中，请保留相同商户号、项目编码和存储配置，窗口结束后再次保存。" type="info" :closable="false"/>
      <div v-if="saveError" class="save-error" role="alert"><strong>项目尚未保存</strong><p>{{saveError}}</p><small v-if="failureDetails.requestId">请求编号：{{failureDetails.requestId}}</small><section v-for="step in failureDetails.steps" :key="step.operation+step.resource"><strong>{{step.name}}</strong><p>AWS 操作：<code>{{step.operation}}</code></p><p>对应 IAM Action：<code>{{step.requiredActions.join(', ')}}</code></p><p>资源：<code>{{step.resource}}</code></p><small v-if="step.awsRequestId">AWS 请求编号：{{step.awsRequestId}}</small></section><router-link :to="`/aws/permissions?configId=${form.storageConfigId}`">查看此存储的 AWS 权限配置指南</router-link></div>
      <el-form ref="formRef" :model="form" :rules="rules" label-width="100px">
      <el-form-item label="商户号" prop="merchantNo"><el-input v-model="form.merchantNo" :disabled="!!editing"/></el-form-item><el-form-item label="项目编码" prop="projectCode"><el-input v-model="form.projectCode" :disabled="!!editing"/></el-form-item><el-form-item label="项目名称" prop="projectName"><el-input v-model="form.projectName"/></el-form-item>
      <el-form-item label="存储配置" prop="storageConfigId"><el-select v-model="form.storageConfigId" :disabled="editing?.storageBindingLocked" style="width:100%"><el-option v-for="s in storages" :key="s.id" :label="`${s.name} · ${s.bucket}`" :value="s.id"/></el-select><small v-if="editing?.storageBindingLocked">已有文件或账单，存储配置不可更换</small></el-form-item>
      <el-form-item v-if="!editing" label="计费币种" prop="currency"><el-input v-model="form.currency" maxlength="3"/></el-form-item><el-form-item label="状态"><el-radio-group v-model="form.status"><el-radio value="ENABLED">启用</el-radio><el-radio value="DISABLED">停用</el-radio></el-radio-group></el-form-item>
    </el-form><template #footer><el-button @click="dialog=false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存项目</el-button></template></el-dialog>
    <el-dialog v-model="currencyDialog" title="计划计费币种" width="460px"><el-alert title="币种只能从下个自然月起生效，历史账单不会被重写" type="info" :closable="false"/><el-form label-width="100px"><el-form-item label="新币种"><el-input v-model="currencyForm.currency" maxlength="3"/></el-form-item><el-form-item label="生效月份"><el-date-picker v-model="currencyForm.effectiveFrom" type="date" value-format="YYYY-MM-DD" :disabled-date="disableCurrencyDate"/></el-form-item></el-form><template #footer><el-button @click="currencyDialog=false">取消</el-button><el-button type="primary" :loading="saving" @click="saveCurrency">确认计划</el-button></template></el-dialog>
  </section>
</template>
<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { createProject, listProjects, removeProject, scheduleProjectCurrency, updateProject } from '@/api/aws/project'
import { listStorageConfigs } from '@/api/aws/storage'
import type { AwsProject, AwsStorageConfig, EnabledStatus, ProjectCreateInput } from '@/types/aws'
import {requestFailureDetails,type RequestFailureDetails} from '@/utils/request'
const saveError=ref(''),failureDetails=ref<RequestFailureDetails>({steps:[]})
const loading=ref(false),saving=ref(false),dialog=ref(false),currencyDialog=ref(false),total=ref(0),rows=ref<AwsProject[]>([]),storages=ref<AwsStorageConfig[]>([]),editing=ref<AwsProject>(),currencyProject=ref<AwsProject>()
const query=reactive({merchantNo:'',page:1,pageSize:20}),formRef=ref<FormInstance>()
type ProjectForm=ProjectCreateInput
const blank=():ProjectForm=>({merchantNo:'',projectCode:'',projectName:'',storageConfigId:0,currency:'USD',status:'ENABLED'})
const form=ref<ProjectForm>(blank()),currencyForm=reactive({currency:'USD',effectiveFrom:''}),rules:FormRules={merchantNo:[{required:true,message:'请输入商户号'}],projectCode:[{required:true,message:'请输入项目编码'}],projectName:[{required:true,message:'请输入项目名称'}],storageConfigId:[{required:true,message:'请选择存储配置'}],currency:[{required:true,pattern:/^[A-Z]{3}$/,message:'请输入三位大写币种'}]}
async function load(){loading.value=true;try{const r=await listProjects(query);rows.value=r.data.items;total.value=r.data.total}finally{loading.value=false}}
async function loadStorages(){const r=await listStorageConfigs({page:1,pageSize:200});storages.value=r.data.items.filter(x=>x.status==='ENABLED')}
function openCreate(){saveError.value='';failureDetails.value={steps:[]};editing.value=undefined;form.value=blank();dialog.value=true}
function openEdit(row:AwsProject){saveError.value='';failureDetails.value={steps:[]};editing.value=row;form.value={merchantNo:row.merchantNo,projectCode:row.projectCode,projectName:row.projectName,storageConfigId:row.storageConfigId,currency:row.currency,status:row.status};dialog.value=true}
async function save(){
  if(!await formRef.value?.validate().catch(()=>false))return
  saveError.value='';failureDetails.value={steps:[]};saving.value=true
  try{
    if(editing.value){
      const payload:{projectName:string;status:EnabledStatus;storageConfigId?:number}={projectName:form.value.projectName,status:form.value.status}
      if(form.value.storageConfigId!==editing.value.storageConfigId)payload.storageConfigId=form.value.storageConfigId
      await updateProject(editing.value.id,payload)
    }else await createProject(form.value)
  }catch(error){saveError.value=error instanceof Error?error.message:'项目保存失败';failureDetails.value=requestFailureDetails(error);return}
  finally{saving.value=false}
  ElMessage.success('项目已保存');dialog.value=false;await load()
}
function nextMonth(){const now=new Date(),date=new Date(Date.UTC(now.getUTCFullYear(),now.getUTCMonth()+1,1));return date.toISOString().slice(0,10)}
function openCurrency(row:AwsProject){currencyProject.value=row;currencyForm.currency=row.pendingCurrency||row.currency;currencyForm.effectiveFrom=row.currencyEffectiveFrom||nextMonth();currencyDialog.value=true}
const localDate=(date:Date)=>`${date.getFullYear()}-${String(date.getMonth()+1).padStart(2,'0')}-${String(date.getDate()).padStart(2,'0')}`
const disableCurrencyDate=(date:Date)=>localDate(date)!==nextMonth()
async function saveCurrency(){const row=currencyProject.value;if(!row||!/^[A-Z]{3}$/.test(currencyForm.currency)||currencyForm.effectiveFrom!==nextMonth()){ElMessage.warning('请选择下个月首日并填写三位大写币种');return}saving.value=true;try{await scheduleProjectCurrency(row.id,currencyForm.currency,currencyForm.effectiveFrom);ElMessage.success('币种变更计划已保存');currencyDialog.value=false;await load()}finally{saving.value=false}}
async function remove(row:AwsProject){await ElMessageBox.confirm(`删除项目「${row.projectName}」？项目必须为空且没有账单。`,'确认删除',{type:'warning'});await removeProject(row.id);ElMessage.success('项目已删除');await load()}
onMounted(()=>{void Promise.all([load(),loadStorages()])})
</script>
<style scoped>
.save-error{margin:16px 0;padding:14px;background:#fff5f5;border:1px solid #fecaca;border-radius:6px;color:#991b1b;overflow-wrap:anywhere}.save-error section{border-top:1px solid #fecaca;margin-top:12px;padding-top:12px}.save-error p{font-size:13px;line-height:1.6}.el-alert{margin-bottom:16px}.project-page{padding:4px}.page-heading{display:flex;justify-content:space-between;align-items:flex-start;margin-bottom:22px}.page-heading h2{margin:2px 0 6px;color:#14213d}.page-heading p{margin:0;color:#64748b;font-size:13px}.eyebrow{color:#2563eb!important;font-weight:700;letter-spacing:.08em}small{display:block;color:#718096;margin-top:4px}
</style>
