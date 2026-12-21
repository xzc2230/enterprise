<template>
  <section class="release-page">
    <header class="page-heading"><div><p class="eyebrow">AWS / 发布编排</p><h2>项目发布单</h2><p>文件可以被多个发布单复用；发布只切换同项目、平台和渠道的活动维度。</p></div><el-button v-hasPermi="['aws:release:add','version:config:add']" type="primary" :disabled="!query.projectId" @click="openCreate">新建发布单</el-button></header>
    <el-alert title="发布单只引用文件，不复制 S3 对象。已发布版本不可修改，请复制后形成新草稿。" type="info" :closable="false" show-icon/>
    <el-form inline class="filters"><el-form-item label="项目"><el-select v-model="query.projectId" filterable style="width:240px" @change="projectChanged"><el-option v-for="item in projects" :key="item.id" :label="`${item.projectName} · ${item.projectCode}`" :value="item.id"/></el-select></el-form-item><el-form-item label="平台"><el-input v-model="query.platform" clearable/></el-form-item><el-form-item label="渠道"><el-input v-model="query.channel" clearable/></el-form-item><el-form-item><el-button type="primary" @click="load">查询</el-button></el-form-item></el-form>
    <el-table v-loading="loading" :data="rows" row-key="id">
      <el-table-column label="版本" min-width="180"><template #default="{row}"><strong>{{row.version}}</strong><small>{{row.releaseNo}}</small></template></el-table-column>
      <el-table-column label="维度" min-width="170"><template #default="{row}">{{row.platform}} / {{row.channel}}<small>{{row.releaseType==='package'?'整包':'热更新'}}</small></template></el-table-column>
      <el-table-column label="文件" width="90"><template #default="{row}">{{row.files.length}} 个</template></el-table-column>
      <el-table-column label="状态" width="110"><template #default="{row}"><el-tag :type="statusType(row.status)">{{releaseStatusLabel(row.status)}}</el-tag></template></el-table-column>
      <el-table-column label="发布时间" min-width="170"><template #default="{row}">{{formatTime(row.publishTime)}}</template></el-table-column>
      <el-table-column label="操作" width="250" fixed="right"><template #default="{row}"><el-button link type="primary" @click="openView(row)">{{row.status==='DRAFT'?'编辑':'查看'}}</el-button><el-button v-if="row.status==='DRAFT'" v-hasPermi="['version:config:publish','aws:release:publish']" link type="success" :disabled="actionBusy" @click="publish(row)">发布</el-button><el-button v-hasPermi="['aws:release:add','version:config:add']" link type="primary" :disabled="actionBusy" @click="copy(row)">复制</el-button><el-button v-if="row.status==='PUBLISHED'" v-hasPermi="['aws:release:offline','version:config:edit']" link type="danger" :disabled="actionBusy" @click="offline(row)">下线</el-button><el-button v-if="row.status==='DRAFT'" v-hasPermi="['version:config:remove','aws:release:remove']" link type="danger" :disabled="actionBusy" @click="remove(row)">删除草稿</el-button></template></el-table-column>
    </el-table>
    <pagination v-show="total>0" v-model:page="query.page" v-model:limit="query.pageSize" :total="total" @pagination="load"/>
    <el-drawer v-model="drawer" :title="editing?`${editing.status==='DRAFT'?'编辑':'查看'} ${editing.version}`:'新建发布单'" size="min(960px, 100vw)" destroy-on-close><ReleaseForm v-if="drawer&&activeProject" :project-id="activeProject.id" :project="activeProject" :release="editing" @saved="saved" @published="published" @cancelled="drawer=false"/></el-drawer>
  </section>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listReleaseProjects as listProjects } from '@/api/version/workspace'
import { copyRelease, listReleases, offlineRelease, deleteRelease, publishRelease } from '@/api/aws/release'
import type { AwsProject, AwsRelease, ReleaseStatus } from '@/types/aws'
import ReleaseForm from './components/ReleaseForm.vue'

const projects=ref<AwsProject[]>([]),rows=ref<AwsRelease[]>([]),total=ref(0),loading=ref(false),drawer=ref(false),actionBusy=ref(false),editing=ref<AwsRelease>()
const query=reactive({projectId:0,platform:'',channel:'',page:1,pageSize:20})
const activeProject=computed(()=>projects.value.find(project=>project.id===query.projectId))
const route=useRoute()
let projectController:AbortController|undefined,listController:AbortController|undefined,actionController:AbortController|undefined,generation=0,actionGeneration=0,disposed=false
const statusLabel:Record<ReleaseStatus,string>={DRAFT:'草稿',PUBLISHED:'已发布',OFFLINE:'已下线'}
function statusType(status:ReleaseStatus){return status==='PUBLISHED'?'success':status==='OFFLINE'?'info':'warning'}
function releaseStatusLabel(status:ReleaseStatus){return statusLabel[status]||status}
function formatTime(value?:string){return value?new Date(value).toLocaleString('zh-CN',{hour12:false}):'—'}
async function loadProjects(){projectController?.abort();const controller=new AbortController();projectController=controller;try{const all:AwsProject[]=[];let page=1,total=0;do{const response=await listProjects({page,pageSize:200},controller.signal);total=response.data.total;if(!response.data.items.length)break;all.push(...response.data.items);page++}while(all.length<total&&!controller.signal.aborted);if(disposed||controller.signal.aborted)return;projects.value=all;if(!query.projectId&&all.length){const requested=Number(route.query.projectId);query.projectId=all.find(project=>project.id===requested)?.id??all[0].id;await load()}}catch(error){if(!controller.signal.aborted)throw error}}
async function load(){if(!query.projectId){rows.value=[];total.value=0;return}listController?.abort();const controller=new AbortController(),run=++generation;listController=controller;loading.value=true;try{const response=await listReleases({projectId:query.projectId,platform:query.platform||undefined,channel:query.channel||undefined,page:query.page,pageSize:query.pageSize},controller.signal);if(disposed||run!==generation)return;rows.value=response.data.items;total.value=response.data.total}catch(error){if(!controller.signal.aborted)throw error}finally{if(run===generation)loading.value=false}}
function projectChanged(){query.page=1;drawer.value=false;actionGeneration++;actionController?.abort();actionBusy.value=false;void load()}
function openCreate(){editing.value=undefined;drawer.value=true}
function openView(row:AwsRelease){editing.value=row;drawer.value=true}
function dialogCancelled(error:unknown){return error==='cancel'||error==='close'}
async function copy(row:AwsRelease){if(actionBusy.value)return;actionBusy.value=true;const controller=new AbortController(),run=++actionGeneration;actionController=controller;try{const response=await copyRelease(row.id,controller.signal);if(disposed||controller.signal.aborted||run!==actionGeneration)return;ElMessage.success('已复制为新草稿');editing.value=response.data;drawer.value=true;await load()}catch(error){if(!controller.signal.aborted)throw error}finally{if(!disposed&&run===actionGeneration)actionBusy.value=false}}
async function offline(row:AwsRelease){if(actionBusy.value)return;actionBusy.value=true;let controller:AbortController|undefined;const run=++actionGeneration;try{try{await ElMessageBox.confirm(`下线版本 ${row.version}？现有下载入口将不再返回该版本。`,'确认下线',{type:'warning'})}catch(error){if(dialogCancelled(error))return;throw error}if(disposed||run!==actionGeneration)return;controller=new AbortController();actionController=controller;await offlineRelease(row.id,controller.signal);if(disposed||controller.signal.aborted||run!==actionGeneration)return;ElMessage.success('版本已下线');await load()}catch(error){if(!controller?.signal.aborted)throw error}finally{if(!disposed&&run===actionGeneration)actionBusy.value=false}}
async function remove(row:AwsRelease){if(actionBusy.value||row.status!=='DRAFT')return;actionBusy.value=true;let controller:AbortController|undefined;const run=++actionGeneration;try{try{await ElMessageBox.confirm(`删除草稿 ${row.version}？文件将保留在文件中心。`,'删除草稿',{type:'warning'})}catch(error){if(dialogCancelled(error))return;throw error}if(disposed||run!==actionGeneration)return;controller=new AbortController();actionController=controller;await deleteRelease(row.id,controller.signal);if(disposed||controller.signal.aborted||run!==actionGeneration)return;ElMessage.success('草稿已删除');await load()}catch(error){if(!controller?.signal.aborted)throw error}finally{if(!disposed&&run===actionGeneration)actionBusy.value=false}}
async function publish(row:AwsRelease){if(actionBusy.value||row.status!=='DRAFT')return;actionBusy.value=true;let controller:AbortController|undefined;const run=++actionGeneration;try{try{await ElMessageBox.confirm(`发布版本 ${row.version}？同项目、平台、渠道和类型的活动版本将被下线。`,'发布已有草稿',{type:'warning'})}catch(error){if(dialogCancelled(error))return;throw error}if(disposed||run!==actionGeneration)return;controller=new AbortController();actionController=controller;await publishRelease(row.id,controller.signal);if(disposed||controller.signal.aborted||run!==actionGeneration)return;ElMessage.success('版本已发布');await load()}catch(error){if(!controller?.signal.aborted)throw error}finally{if(!disposed&&run===actionGeneration)actionBusy.value=false}}
async function saved(){drawer.value=false;await load()}
async function published(){drawer.value=false;await load()}
async function openLinkedRelease(){
  await loadProjects()
  const projectId=Number(route.query.projectId)
  const releaseId=Number(route.query.releaseId)
  if(disposed||!Number.isSafeInteger(releaseId)||releaseId<=0||query.projectId!==projectId)return
  const onPage=rows.value.find(item=>item.releaseId===releaseId)
  if(onPage){openView(onPage);return}
  const controller=new AbortController()
  projectController=controller
  const currentGeneration=generation
  for(let page=1;;page++){
    const result=await listReleases({projectId,page,pageSize:200},controller.signal).catch(error=>{
      if(!controller.signal.aborted)throw error
    })
    if(disposed||generation!==currentGeneration||controller.signal.aborted)return
    if(!result)return
    const {data}=result
    const release=data.items.find(item=>item.releaseId===releaseId)
    if(release){openView(release);return}
    if(!data.items.length||page*200>=data.total)break
  }
  ElMessage.warning('未找到关联发布单，或当前账号没有查看权限')
}
onMounted(()=>void openLinkedRelease());onBeforeUnmount(()=>{disposed=true;generation++;actionGeneration++;projectController?.abort();listController?.abort();actionController?.abort()})
defineExpose({query,rows,drawer,editing,actionBusy,load,copy,offline,remove,publish,openCreate,openView})
</script>

<style scoped>
.release-page{padding:4px}.page-heading{display:flex;justify-content:space-between;align-items:flex-start;margin-bottom:18px}.page-heading h2{margin:2px 0 6px;color:#14213d}.page-heading p{margin:0;color:#64748b;font-size:13px}.eyebrow{color:#2563eb!important;font-weight:700;letter-spacing:.08em}.filters{margin-top:18px}.el-table strong{color:#17233d}.el-table small{display:block;color:#718096;margin-top:4px}
</style>
