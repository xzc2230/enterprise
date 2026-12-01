<template>
  <section class="bill-detail" v-loading="loading">
    <header class="detail-heading"><div><el-button link type="primary" @click="router.push('/aws/bills')">← 返回账单</el-button><p class="eyebrow">BILL / {{bill?.id||route.params.id}}</p><h2>{{bill?`${bill.periodStart} — ${bill.periodEnd}`:'账单明细'}}</h2><p>{{bill?`项目 #${bill.projectId} · ${bill.periodType==='MONTH'?'月度':'日度'}估算`:'正在读取账单证据'}}</p></div><div class="actions" v-if="bill"><el-button v-if="auth.hasPermission('aws:bill:recalculate')" :disabled="acting||bill.status==='FROZEN'" :loading="acting" @click="recalculate">重新计算</el-button><el-button v-if="auth.hasPermission('aws:bill:freeze')&&bill.status!=='FROZEN'" type="primary" :disabled="acting" :loading="acting" @click="freeze">冻结账单</el-button><el-button v-if="auth.hasPermission('aws:bill:export')" :disabled="acting" @click="download">导出 CSV</el-button></div></header>
    <el-alert class="disclaimer" :title="details?.disclaimer||bill?.disclaimer||'平台估算账单，不等同于 AWS 官方结算单'" type="warning" :closable="false" show-icon/>
    <div v-if="bill" class="summary-grid"><article><span>估算合计</span><strong>{{money(bill.totalAmount,bill.currency)}}</strong><small>{{bill.currency}}</small></article><article><span>状态</span><strong>{{billStatusLabel(bill.status)}}</strong><small>{{bill.status==='FROZEN'?'已形成不可变快照':'仍可重新计算'}}</small></article><article><span>计算时间</span><strong>{{formatTime(bill.calculatedAt)}}</strong><small>费用规则以计算时间为准</small></article></div>
    <section class="evidence"><header><div><p class="eyebrow">计算证据轨迹</p><h3>原始用量 × 计价单位 × 单价</h3></div><span>{{details?.items.length||0}} 条</span></header><el-table :data="details?.items||[]" empty-text="没有可展示的费用明细">
      <el-table-column label="费用项" min-width="180"><template #default="{row}"><strong>{{billingItemLabel(row.item)}}</strong><small>规则 #{{row.priceRuleId}}</small></template></el-table-column>
      <el-table-column label="原始量" min-width="160"><template #default="{row}"><code>{{row.rawQuantity}}</code><small>{{row.unit}}</small></template></el-table-column>
      <el-table-column label="计价单位" min-width="130"><template #default="{row}">{{row.unitSize}} {{row.unit}}</template></el-table-column>
      <el-table-column label="单价" min-width="150"><template #default="{row}">{{money(row.unitPrice,bill?.currency||'USD')}}</template></el-table-column>
      <el-table-column label="估算金额" min-width="160"><template #default="{row}"><strong class="amount">{{money(row.amount,bill?.currency||'USD')}}</strong></template></el-table-column>
    </el-table></section>
  </section>
</template>

<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { exportBill, freezeBill, getBill, getBillDetails, recalculateBill } from '@/api/aws/billing'
import { useAuthStore } from '@/stores/auth'
import type { AwsBillDetails, AwsBillSummary, BillingItem, BillStatus } from '@/types/aws'
const route=useRoute(),router=useRouter(),auth=useAuthStore(),bill=ref<AwsBillSummary>(),details=ref<AwsBillDetails>(),loading=ref(false),acting=ref(false)
let controller:AbortController|undefined,actionController:AbortController|undefined,generation=0,actionGeneration=0,disposed=false
const statusLabel:Record<BillStatus,string>={OPEN:'待计算',CALCULATED:'已计算',FROZEN:'已冻结'}
const itemLabel:Record<BillingItem,string>={STORAGE_GB_DAY:'存储 GB-日',UPLOAD_REQUEST:'上传请求',DOWNLOAD_REQUEST:'下载请求',DOWNLOAD_GB:'下载流量'}
function billStatusLabel(status:BillStatus){return statusLabel[status]||status}
function billingItemLabel(item:BillingItem){return itemLabel[item]||item}
const id=()=>Number(route.params.id)
function money(value:string,currency:string){const number=Number(value);if(!Number.isFinite(number))return `${currency} ${value}`;try{return new Intl.NumberFormat('zh-CN',{style:'currency',currency,minimumFractionDigits:2,maximumFractionDigits:8}).format(number)}catch{return `${currency} ${value}`}}
function formatTime(value?:string){return value?new Date(value).toLocaleString('zh-CN',{hour12:false}):'—'}
async function load(){if(!Number.isSafeInteger(id())||id()<1){await router.replace('/aws/bills');return}controller?.abort();const current=new AbortController(),run=++generation;controller=current;loading.value=true;try{const [billResponse,detailsResponse]=await Promise.all([getBill(id(),current.signal),getBillDetails(id(),current.signal)]);if(disposed||run!==generation)return;bill.value=billResponse.data;details.value=detailsResponse.data}catch(error){if(!current.signal.aborted)throw error}finally{if(run===generation)loading.value=false}}
function beginAction(run=++actionGeneration){actionController?.abort();const controller=new AbortController();actionController=controller;return{controller,run}}
function actionCurrent(run:number,controller:AbortController){return !disposed&&!controller.signal.aborted&&run===actionGeneration}
function dialogCancelled(error:unknown){return error==='cancel'||error==='close'}
async function recalculate(){if(acting.value)return;if(!bill.value||bill.value.status==='FROZEN'){ElMessage.warning('冻结账单不可重新计算');return}acting.value=true;const gate=++actionGeneration;let action:ReturnType<typeof beginAction>|undefined;try{try{await ElMessageBox.confirm('重新计算会按当前已生效的价格规则更新估算金额。继续？','重新计算账单',{type:'warning'})}catch(error){if(dialogCancelled(error))return;throw error}if(disposed||gate!==actionGeneration)return;action=beginAction(gate);await recalculateBill(bill.value.id,crypto.randomUUID(),action.controller.signal);if(!actionCurrent(action.run,action.controller))return;ElMessage.success('账单已重新计算');await load()}catch(error){if(!action?.controller.signal.aborted)throw error}finally{if(!disposed&&(action?actionCurrent(action.run,action.controller):gate===actionGeneration))acting.value=false}}
async function freeze(){if(acting.value||!bill.value||bill.value.status==='FROZEN')return;acting.value=true;const gate=++actionGeneration;let action:ReturnType<typeof beginAction>|undefined;try{try{await ElMessageBox.confirm('冻结后账单不可重新计算。确认冻结？','冻结账单',{type:'warning'})}catch(error){if(dialogCancelled(error))return;throw error}if(disposed||gate!==actionGeneration)return;action=beginAction(gate);await freezeBill(bill.value.id,action.controller.signal);if(!actionCurrent(action.run,action.controller))return;ElMessage.success('账单已冻结');await load()}catch(error){if(!action?.controller.signal.aborted)throw error}finally{if(!disposed&&(action?actionCurrent(action.run,action.controller):gate===actionGeneration))acting.value=false}}
async function download(){if(acting.value||!bill.value)return;acting.value=true;const action=beginAction(),billId=bill.value.id;try{const blob=await exportBill(billId,action.controller.signal);if(!actionCurrent(action.run,action.controller))return;const url=URL.createObjectURL(blob),anchor=document.createElement('a');anchor.href=url;anchor.download=`bill-${billId}.csv`;anchor.rel='noopener';document.body.append(anchor);anchor.click();anchor.remove();setTimeout(()=>URL.revokeObjectURL(url),0)}catch(error){if(!action.controller.signal.aborted)throw error}finally{if(actionCurrent(action.run,action.controller))acting.value=false}}
onMounted(()=>void load());watch(()=>route.params.id,()=>{actionGeneration++;actionController?.abort();acting.value=false;void load()});onBeforeUnmount(()=>{disposed=true;generation++;actionGeneration++;controller?.abort();actionController?.abort()})
defineExpose({bill,details,acting,load,recalculate,freeze,download})
</script>

<style scoped>
.bill-detail{padding:4px}.detail-heading{display:flex;justify-content:space-between;align-items:flex-start;margin-bottom:16px}.detail-heading h2{margin:2px 0 6px;color:#14213d}.detail-heading p{margin:0;color:#64748b;font-size:13px}.eyebrow{color:#2563eb!important;font-weight:700;letter-spacing:.08em}.actions{display:flex;gap:8px}.disclaimer{margin-bottom:18px}.summary-grid{display:grid;grid-template-columns:1.2fr 1fr 1.3fr;gap:12px;margin-bottom:18px}.summary-grid article{border:1px solid #dbe4ef;border-radius:10px;padding:16px;background:#fff}.summary-grid span,.summary-grid small{display:block;color:#718096;font-size:12px}.summary-grid strong{display:block;margin:8px 0;color:#12304a;font-size:20px}.evidence{border:1px solid #dbe4ef;border-radius:12px;overflow:hidden}.evidence>header{display:flex;align-items:center;justify-content:space-between;padding:16px 18px;background:#f6f9fd}.evidence h3{margin:2px 0;color:#17233d}.evidence p{margin:0}.el-table small{display:block;color:#718096;margin-top:4px}.amount{color:#164e63;font-variant-numeric:tabular-nums}@media(max-width:900px){.summary-grid{grid-template-columns:1fr}.detail-heading{display:block}.actions{margin-top:14px}}
</style>
