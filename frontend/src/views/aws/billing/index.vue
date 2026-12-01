<template>
  <section class="billing-page">
    <header class="page-heading"><div><p class="eyebrow">AWS / 成本证据</p><h2>项目估算账单</h2><p>按项目汇总存储、请求和下载流量；金额用于内部估算与核对。</p></div></header>
    <el-alert class="disclaimer" :title="disclaimer" type="warning" :closable="false" show-icon/>
    <el-form inline class="filters">
      <el-form-item label="商户号"><el-input v-model="query.merchantNo" clearable/></el-form-item>
      <el-form-item label="项目"><el-select v-model="query.projectId" clearable filterable style="width:220px"><el-option v-for="item in projects" :key="item.id" :label="`${item.projectName} · ${item.projectCode}`" :value="item.id"/></el-select></el-form-item>
      <el-form-item label="周期"><el-select v-model="query.periodType" clearable><el-option label="日" value="DAY"/><el-option label="月" value="MONTH"/></el-select></el-form-item>
      <el-form-item label="状态"><el-select v-model="query.status" clearable><el-option label="待计算" value="OPEN"/><el-option label="已计算" value="CALCULATED"/><el-option label="已冻结" value="FROZEN"/></el-select></el-form-item>
      <el-form-item label="期间"><el-date-picker v-model="period" type="daterange" value-format="YYYY-MM-DD" range-separator="至" start-placeholder="开始日期" end-placeholder="结束日期"/></el-form-item>
      <el-form-item><el-button type="primary" @click="search">查询</el-button></el-form-item>
    </el-form>
    <el-table v-loading="loading" :data="rows" row-key="id">
      <el-table-column label="项目" min-width="180"><template #default="{row}"><strong>{{projectName(row.projectId)}}</strong><small>#{{row.projectId}}</small></template></el-table-column>
      <el-table-column label="账期" min-width="180"><template #default="{row}">{{row.periodStart}} — {{row.periodEnd}}<small>{{row.periodType==='MONTH'?'月度':'日度'}}</small></template></el-table-column>
      <el-table-column label="存储" min-width="120"><template #default="{row}">{{money(row.storageAmount,row.currency)}}</template></el-table-column>
      <el-table-column label="请求" min-width="120"><template #default="{row}">{{money(row.requestAmount,row.currency)}}</template></el-table-column>
      <el-table-column label="流量" min-width="120"><template #default="{row}">{{money(row.transferAmount,row.currency)}}</template></el-table-column>
      <el-table-column label="估算合计" min-width="150"><template #default="{row}"><strong class="amount">{{money(row.totalAmount,row.currency)}}</strong></template></el-table-column>
      <el-table-column label="状态" width="105"><template #default="{row}"><el-tag :type="row.status==='FROZEN'?'info':row.status==='CALCULATED'?'success':'warning'">{{billStatusLabel(row.status)}}</el-tag></template></el-table-column>
      <el-table-column label="计算时间" min-width="170"><template #default="{row}">{{formatTime(row.calculatedAt)}}</template></el-table-column>
      <el-table-column label="操作" width="100" fixed="right"><template #default="{row}"><el-button link type="primary" @click="router.push(`/aws/bills/${row.id}`)">查看明细</el-button></template></el-table-column>
    </el-table>
    <pagination v-show="total>0" v-model:page="query.page" v-model:limit="query.pageSize" :total="total" @pagination="load"/>
  </section>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { listBills } from '@/api/aws/billing'
import { listProjects } from '@/api/aws/project'
import type { AwsBillSummary, AwsProject, BillStatus } from '@/types/aws'
const router=useRouter(),projects=ref<AwsProject[]>([]),rows=ref<AwsBillSummary[]>([]),total=ref(0),loading=ref(false),disclaimer=ref('平台估算账单，不等同于 AWS 官方结算单'),period=ref<[string,string]|[]>([])
const query=reactive<{merchantNo:string;projectId?:number;periodType?:'DAY'|'MONTH';status?:BillStatus;page:number;pageSize:number}>({merchantNo:'',page:1,pageSize:20})
const statusLabel:Record<BillStatus,string>={OPEN:'待计算',CALCULATED:'已计算',FROZEN:'已冻结'}
function billStatusLabel(status:BillStatus){return statusLabel[status]||status}
let projectsController:AbortController|undefined,listController:AbortController|undefined,generation=0,disposed=false
function projectName(id:number){return projects.value.find(x=>x.id===id)?.projectName||`项目 #${id}`}
function money(value:string,currency:string){const number=Number(value);if(!Number.isFinite(number))return `${currency} ${value}`;try{return new Intl.NumberFormat('zh-CN',{style:'currency',currency,minimumFractionDigits:2,maximumFractionDigits:6}).format(number)}catch{return `${currency} ${value}`}}
function formatTime(value?:string){return value?new Date(value).toLocaleString('zh-CN',{hour12:false}):'—'}
async function loadProjects(){projectsController?.abort();const controller=new AbortController();projectsController=controller;try{const all:AwsProject[]=[];let page=1,total=0;do{const response=await listProjects({page,pageSize:200},controller.signal);total=response.data.total;if(!response.data.items.length)break;all.push(...response.data.items);page++}while(all.length<total&&!controller.signal.aborted);if(!disposed&&!controller.signal.aborted)projects.value=all}catch(error){if(!controller.signal.aborted)throw error}}
async function load(){listController?.abort();const controller=new AbortController(),run=++generation;listController=controller;loading.value=true;try{const response=await listBills({merchantNo:query.merchantNo||undefined,projectId:query.projectId,periodType:query.periodType,status:query.status,periodStart:period.value[0],periodEnd:period.value[1],page:query.page,pageSize:query.pageSize},controller.signal);if(disposed||run!==generation)return;rows.value=response.data.items;total.value=response.data.total;disclaimer.value=response.data.disclaimer||disclaimer.value}catch(error){if(!controller.signal.aborted)throw error}finally{if(run===generation)loading.value=false}}
function search(){query.page=1;void load()}
onMounted(()=>{void loadProjects();void load()});onBeforeUnmount(()=>{disposed=true;generation++;projectsController?.abort();listController?.abort()})
defineExpose({query,period,load})
</script>

<style scoped>
.billing-page{padding:4px}.page-heading{margin-bottom:16px}.page-heading h2{margin:2px 0 6px;color:#14213d}.page-heading p{margin:0;color:#64748b;font-size:13px}.eyebrow{color:#2563eb!important;font-weight:700;letter-spacing:.08em}.disclaimer{margin-bottom:18px}.amount{font-variant-numeric:tabular-nums;color:#164e63}.el-table small{display:block;color:#718096;margin-top:4px}.filters :deep(.el-select){min-width:130px}
</style>
