<template>
  <el-form ref="formRef" :model="form" :rules="rules" label-width="104px" class="release-form">
    <el-alert v-if="immutable" title="非草稿发布单不可修改；需要调整时请复制为新草稿。" type="info" :closable="false" />
    <div class="form-grid">
      <el-form-item label="平台" prop="platform"><el-select v-model="form.platform" :disabled="immutable"><el-option label="iOS" value="ios"/><el-option label="Android" value="android"/><el-option label="桌面端" value="desktop"/></el-select></el-form-item>
      <el-form-item label="渠道" prop="channel"><el-input v-model="form.channel" :disabled="immutable" maxlength="32"/></el-form-item>
      <el-form-item label="发布类型"><el-radio-group v-model="form.releaseType" :disabled="immutable" @change="normalizePrimaryRole"><el-radio value="package">整包</el-radio><el-radio value="hot">热更新</el-radio></el-radio-group></el-form-item>
      <el-form-item label="版本号" prop="version"><el-input v-model="form.version" :disabled="immutable" maxlength="32"/></el-form-item>
      <el-form-item label="最低版本" :prop="form.releaseType==='package'?'minVersion':''"><el-input v-model="form.minVersion" :disabled="immutable" maxlength="32"/></el-form-item>
      <el-form-item label="更新策略"><el-checkbox v-model="form.forceUpdate" :disabled="immutable">强制更新</el-checkbox><el-checkbox v-model="form.redirectToStore" :disabled="immutable">跳转商店</el-checkbox></el-form-item>
    </div>
    <el-form-item label="标题"><el-input v-model="form.title" :disabled="immutable" maxlength="128"/></el-form-item>
    <el-form-item label="更新说明"><el-input v-model="form.content" :disabled="immutable" type="textarea" :rows="3"/></el-form-item>
    <section class="file-picker">
      <header><div><strong>发布文件</strong><small>只展示当前项目中可用的文件；整包必须有一个安装包，热更新必须有一个清单。</small></div><AwsUpload v-if="canWrite" v-hasPermi="['version:config:edit','aws:file:upload']" :context="{projectId:props.projectId}" :upload-type="form.releaseType" button-text="上传发布文件" @uploaded="uploadedFile"/><el-button v-if="!immutable" :loading="loadingFiles" @click="loadFiles(true)">刷新文件</el-button></header>
      <div class="release-browser" :class="{ 'has-folder-tree': activeProject }">
        <ProjectTree v-if="activeProject" :projects="[activeProject]" :project-id="projectId" :folder-id="folderId" :load-folders="listReleaseFolders" directories-only @folder="openDirectory" />
        <div class="release-directory-files">
          <nav v-if="activeProject" class="directory-breadcrumb" aria-label="当前目录">
            <el-button link type="primary" @click="browseDirectory([])">{{activeProject.projectName}}</el-button>
            <template v-for="(folder,index) in folderPath" :key="folder.id">
              <span aria-hidden="true">/</span><el-button link type="primary" @click="browseDirectory(folderPath.slice(0,index+1))">{{folder.folderName}}</el-button>
            </template>
          </nav>
          <el-table v-loading="loadingFiles" :data="availableFiles" row-key="id" height="250" empty-text="当前目录没有可用于发布的文件">
            <el-table-column v-if="canWrite" width="46"><template #default="{row}"><el-checkbox :aria-label="`选择 ${row.displayName}`" :model-value="!!selected(row.id)" :disabled="loadingFiles||(!selected(row.id)&&row.status!=='AVAILABLE')" @change="toggleFile(row)"/></template></el-table-column>
            <el-table-column label="名称" min-width="170"><template #default="{row}"><div class="release-file-name"><el-icon><Document /></el-icon><div><strong>{{row.displayName}}</strong><small>{{row.contentType||'未知类型'}}</small><el-tag v-if="row.status!=='AVAILABLE'" size="small" type="danger">{{row.unavailableReason||fileStatusLabel(row.status)}}</el-tag></div></div></template></el-table-column>
            <el-table-column label="大小" width="92"><template #default="{row}">{{formatBytes(row.sizeBytes)}}</template></el-table-column>
            <el-table-column label="校验" width="106"><template #default="{row}"><code>{{row.sha256?`${row.sha256.slice(0,8)}…`:'—'}}</code></template></el-table-column>
            <el-table-column label="现有引用" min-width="125"><template #default="{row}"><template v-if="row.references?.length"><el-tag v-for="reference in row.references" :key="`${reference.releaseId}-${reference.fileRole}`" size="small" class="reference-tag">{{reference.releaseNo}} · {{reference.fileRole}}</el-tag></template><span v-else>{{referencePlaceholder(row)}}</span></template></el-table-column>
          </el-table>
          <div v-if="fileTotal>0" class="pager"><el-pagination v-model:current-page="filePage" :page-size="filePageSize" :total="fileTotal" layout="prev, pager, next, total" @current-change="loadFiles()"/></div>
        </div>
      </div>
      <section v-if="selectedRows.length" class="release-selected-files">
        <h3>已选发布文件（{{selectedRows.length}}）</h3>
        <el-table :data="selectedRows" row-key="fileId">
          <el-table-column label="名称" min-width="160"><template #default="{row}"><strong>{{row.file?.displayName||`文件 #${row.fileId}`}}</strong><small>{{row.directory||`#${row.fileId}`}}</small><el-tag v-if="row.file&&row.file.status!=='AVAILABLE'" size="small" type="danger">{{row.file.unavailableReason||fileStatusLabel(row.file.status)}}</el-tag></template></el-table-column>
          <el-table-column label="角色" width="136"><template #default="{row}"><el-select :model-value="row.fileRole" :disabled="!canWrite" @update:model-value="setRole(row.fileId,$event)"><el-option v-for="role in roles" :key="role" :label="roleLabels[role]" :value="role"/></el-select></template></el-table-column>
          <el-table-column label="必须" width="70"><template #default="{row}"><el-switch :model-value="row.requiredFlag" :disabled="!canWrite" @update:model-value="setRequired(row.fileId,$event)"/></template></el-table-column>
          <el-table-column label="现有引用" min-width="125"><template #default="{row}"><template v-if="row.file?.references?.length"><el-tag v-for="reference in row.file.references" :key="`${reference.releaseId}-${reference.fileRole}`" size="small" class="reference-tag">{{reference.releaseNo}} · {{reference.fileRole}}</el-tag></template><span v-else>{{referencePlaceholder(row.file)}}</span></template></el-table-column>
          <el-table-column v-if="canWrite" label="操作" width="75"><template #default="{row}"><el-button link type="danger" @click="removeSelected(row.fileId)">移除</el-button></template></el-table-column>
        </el-table>
      </section>
    </section>
    <div class="actions"><el-button @click="$emit('cancelled')">关闭</el-button><el-button v-if="canWrite" type="primary" :loading="saving" @click="save(false)">保存草稿</el-button><el-button v-if="canPublish" type="success" :loading="saving" @click="save(true)">保存并发布</el-button></div>
  </el-form>
</template>

<script setup lang="ts">
import AwsUpload from '@/components/AwsUpload/index.vue'
import ProjectTree from '@/views/aws/files/components/ProjectTree.vue'
import { computed, onBeforeUnmount, reactive, ref, watch, type PropType } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { createRelease, listReleases, publishRelease, updateRelease } from '@/api/aws/release'
import { getReleaseFile as getFile, listReleaseFiles as listFiles, listReleaseFolders } from '@/api/version/workspace'
import { useAuthStore } from '@/stores/auth'
import type { AwsFileObject, AwsFolder, AwsProject, AwsRelease, AwsReleaseInput, FileReference, FileRole, FileStatus } from '@/types/aws'

const props=defineProps({projectId:{type:Number,required:true},project:{type:Object as PropType<AwsProject>},release:{type:Object as PropType<AwsRelease>}})
const emit=defineEmits<{saved:[releaseId:number];published:[releaseId:number];cancelled:[]}>()
const auth=useAuthStore()
interface ReleaseCandidate extends AwsFileObject { references?: FileReference[]; unavailableReason?: string; referenceLookupFailed?: boolean }
const DETAIL_CONCURRENCY=3
const formRef=ref<FormInstance>(),saving=ref(false),loadingFiles=ref(false),candidateCache=ref(new Map<number,ReleaseCandidate>()),filePage=ref(1),filePageSize=ref(20),fileTotal=ref(0),persistedId=ref<number>()
const visibleFileIds=ref<number[]>([])
const availableFiles=computed(()=>visibleFileIds.value.map(id=>candidateCache.value.get(id)).filter((file):file is ReleaseCandidate=>!!file))
const folderPath=ref<AwsFolder[]>([])
const directoryNames=ref(new Map<number,string>())
const activeProject=computed(()=>props.project?.id===props.projectId?props.project:undefined)
const folderId=computed(()=>folderPath.value[folderPath.value.length-1]?.id??activeProject.value?.rootFolderId)
let filesController:AbortController|undefined,saveController:AbortController|undefined,generation=0,saveGeneration=0,disposed=false
const blank=():AwsReleaseInput=>({projectId:props.projectId,platform:'android',channel:'stable',releaseType:'package',version:'',minVersion:'',forceUpdate:false,redirectToStore:false,title:'',content:'',files:[]})
const form=reactive<AwsReleaseInput>(blank())
const selectedRows=computed(()=>form.files.map(link=>{
  const file=candidateCache.value.get(link.fileId)
  return {...link,file,directory:file?directoryNames.value.get(file.folderId):undefined}
}))
const immutable=computed(()=>!!props.release&&props.release.status!=='DRAFT')
const canWrite=computed(()=>!immutable.value&&(auth.hasPermission(props.release?'aws:release:edit':'aws:release:add')||auth.hasPermission(props.release?'version:config:edit':'version:config:add')))
const canPublish=computed(()=>canWrite.value&&(auth.hasPermission('aws:release:publish')||auth.hasPermission('version:config:publish')))
const roles:FileRole[]=['PACKAGE','MANIFEST','RESOURCE','ATTACHMENT']
const roleLabels:Record<FileRole,string>={PACKAGE:'安装包',MANIFEST:'清单',RESOURCE:'资源',ATTACHMENT:'附件'}
const rules:FormRules={platform:[{required:true,message:'请选择平台'}],channel:[{required:true,message:'请输入渠道'}],version:[{required:true,message:'请输入版本号'}],minVersion:[{validator:(_:unknown,value:string|undefined,done:(error?:Error)=>void)=>form.releaseType==='package'&&!value?.trim()?done(new Error('整包发布必须填写最低版本')):done()}]}

function hydrate(){persistedId.value=props.release?.id;candidateCache.value=new Map();Object.assign(form,blank(),props.release?{projectId:props.release.projectId,platform:props.release.platform,channel:props.release.channel,releaseType:props.release.releaseType,version:props.release.version,minVersion:props.release.minVersion||'',forceUpdate:props.release.forceUpdate,redirectToStore:props.release.redirectToStore,title:props.release.title||'',content:props.release.content||'',files:props.release.files.map(x=>({...x}))}:{})}
function selected(id:number){return form.files.find(x=>x.fileId===id)}
function removeSelected(id:number){form.files=form.files.filter(link=>link.fileId!==id)}
function toggleFile(file:AwsFileObject){const at=form.files.findIndex(x=>x.fileId===file.id);if(at>=0){form.files.splice(at,1);return}if(file.status!=='AVAILABLE'){ElMessage.warning('回收、删除或失败的文件不能加入发布单');return}const primary=form.releaseType==='package'?'PACKAGE':'MANIFEST';form.files.push({fileId:file.id,fileRole:form.files.some(x=>x.fileRole===primary)?'RESOURCE':primary,sortOrder:form.files.length,requiredFlag:true})}
function setRole(fileId:number,role:FileRole){const link=selected(fileId);if(link){link.fileRole=role;enforceSinglePrimary(fileId)}}
function setRequired(fileId:number,value:boolean){const link=selected(fileId);if(link)link.requiredFlag=value}
function enforceSinglePrimary(fileId:number){const current=selected(fileId),primary=form.releaseType==='package'?'PACKAGE':'MANIFEST';if(current?.fileRole!==primary)return;form.files.forEach(x=>{if(x.fileId!==fileId&&x.fileRole===primary)x.fileRole='RESOURCE'})}
function normalizePrimaryRole(){const primary:FileRole=form.releaseType==='package'?'PACKAGE':'MANIFEST',other:FileRole=form.releaseType==='package'?'MANIFEST':'PACKAGE';form.files.forEach(x=>{if(x.fileRole===other)x.fileRole='RESOURCE'});if(form.files.length&&!form.files.some(x=>x.fileRole===primary))form.files[0].fileRole=primary}
function openDirectory(folder:AwsFolder,path:AwsFolder[]){
  if(folder.projectId===props.projectId)browseDirectory(path)
}

function browseDirectory(path:AwsFolder[]){
  folderPath.value=path
  if(activeProject.value&&folderId.value!==undefined){
    directoryNames.value.set(folderId.value,[activeProject.value.projectName,...path.map(folder=>folder.folderName)].join(' / '))
  }
  filePage.value=1
  fileTotal.value=0
  visibleFileIds.value=[]
  void loadFiles()
}

async function loadFiles(refreshDetails=false){
  filesController?.abort()
  const controller=new AbortController(),run=++generation,projectId=props.projectId
  filesController=controller
  loadingFiles.value=true
  const current=()=>!disposed&&!controller.signal.aborted&&run===generation
  try {
    const {data}=await listFiles({projectId,folderId:folderId.value,status:'AVAILABLE',page:filePage.value,pageSize:filePageSize.value},controller.signal)
    if(!current())return
    for(const file of data.items){
      const references=candidateCache.value.get(file.id)?.references
      candidateCache.value.set(file.id,{...file,references})
    }
    visibleFileIds.value=data.items.map(file=>file.id)
    fileTotal.value=data.total
    const detailIds=[...new Set([...form.files.map(link=>link.fileId),...visibleFileIds.value])]
      .filter(id=>refreshDetails||candidateCache.value.get(id)?.references===undefined)
    void loadFileDetails(detailIds,projectId,controller.signal,current)
  } catch {
    if(current()){
      visibleFileIds.value=[]
      fileTotal.value=0
    }
  } finally {
    if(run===generation)loadingFiles.value=false
  }
}

async function loadFileDetails(ids:number[],projectId:number,signal:AbortSignal,current:()=>boolean){
  for(let offset=0;offset<ids.length&&current();offset+=DETAIL_CONCURRENCY){
    await Promise.all(ids.slice(offset,offset+DETAIL_CONCURRENCY).map(async id=>{
      const result=await getFile(id,signal,true).catch(()=>undefined)
      if(!current())return
      if(result?.data.projectId===projectId&&result.data.id===id){
        candidateCache.value.set(id,result.data)
        return
      }
      const known=candidateCache.value.get(id)
      if(!result&&known){
        candidateCache.value.set(id,{...known,referenceLookupFailed:true})
        return
      }
      candidateCache.value.set(id,{id,projectId,folderId:known?.folderId??0,displayName:known?.displayName||`文件 #${id}`,
        contentType:known?.contentType??null,sizeBytes:known?.sizeBytes??null,status:'FAILED',unavailableReason:'文件详情读取失败'})
    }))
  }
}

function referencePlaceholder(file?:ReleaseCandidate){
  if(file?.referenceLookupFailed||file?.unavailableReason)return '引用暂不可用'
  return file?.references?'—':'加载中'
}

function validateFiles(){const primary=form.releaseType==='package'?'PACKAGE':'MANIFEST';if(form.files.filter(x=>x.fileRole===primary).length!==1){ElMessage.warning(`请选择且仅选择一个${roleLabels[primary]}`);return false}if(form.files.some(link=>!candidateCache.value.has(link.fileId))){ElMessage.warning('已选文件正在加载，请稍后再保存');return false}const unavailable=form.files.find(link=>candidateCache.value.get(link.fileId)?.status!=='AVAILABLE');if(unavailable){ElMessage.warning(`文件 #${unavailable.fileId} 已回收、删除或不可访问，请移除后再保存或发布`);return false}return true}
function dialogCancelled(error:unknown){return error==='cancel'||error==='close'}
async function confirmReplacement(id:number|undefined,signal:AbortSignal){let page=1,total=0;do{const active=await listReleases({projectId:props.projectId,platform:form.platform,channel:form.channel,page,pageSize:200},signal);total=active.data.total;const replaced=active.data.items.find(x=>x.status==='PUBLISHED'&&x.releaseType===form.releaseType&&x.id!==id);if(replaced){try{await ElMessageBox.confirm(`发布后将下线同平台、同渠道、同发布类型的活动版本 ${replaced.version}。继续发布？`,'替换活动发布维度',{type:'warning',confirmButtonText:'确认替换并发布'});return true}catch(error){if(dialogCancelled(error))return false;throw error}}if(!active.data.items.length)return true;page++}while((page-1)*200<total&&!signal.aborted);return true}
async function save(andPublish:boolean){if(saving.value||!await formRef.value?.validate().catch(()=>false)||disposed||!validateFiles())return;saveController?.abort();const controller=new AbortController(),run=++saveGeneration;saveController=controller;saving.value=true;try{form.projectId=props.projectId;form.files.forEach((x,index)=>x.sortOrder=index);if(andPublish&&!await confirmReplacement(persistedId.value,controller.signal))return;if(disposed||controller.signal.aborted||run!==saveGeneration)return;const response=persistedId.value?await updateRelease(persistedId.value,{...form,files:form.files.map(x=>({...x}))},controller.signal):await createRelease({...form,files:form.files.map(x=>({...x}))},controller.signal);if(disposed||controller.signal.aborted||run!==saveGeneration)return;persistedId.value=response.data.id;if(andPublish){const published=await publishRelease(response.data.id,controller.signal);if(disposed||controller.signal.aborted||run!==saveGeneration)return;emit('published',published.data.id);ElMessage.success('发布成功')}else{emit('saved',response.data.id);ElMessage.success('草稿已保存')}}catch(error){if(!controller.signal.aborted)throw error}finally{if(run===saveGeneration)saving.value=false}}
let uploadSelectionController:AbortController|undefined
async function uploadedFile(result:{fileId:number;projectId:number}){
  if(disposed||!canWrite.value||result.projectId!==props.projectId)return
  uploadSelectionController?.abort()
  const controller=new AbortController();uploadSelectionController=controller
  try{
    const response=await getFile(result.fileId,controller.signal)
    if(disposed||controller.signal.aborted||!canWrite.value||result.projectId!==props.projectId)return
    const file=response.data
    if(file.projectId!==props.projectId||file.status!=='AVAILABLE'){ElMessage.warning('上传文件尚不可用，请刷新文件列表');return}
    const cache=new Map(candidateCache.value);cache.set(file.id,file);candidateCache.value=cache
    const primary=form.releaseType==='package'?'PACKAGE':'MANIFEST'
    form.files=form.files.filter(link=>link.fileRole!==primary&&link.fileId!==file.id)
    form.files.push({fileId:file.id,fileRole:primary,sortOrder:form.files.length,requiredFlag:true})
    filePage.value=1
    await loadFiles()
  }catch(error){if(!controller.signal.aborted)ElMessage.error(error instanceof Error?error.message:'文件已上传，请刷新后选择文件')}
}
function formatBytes(value:number|null){if(value==null)return '待确认';if(value<1024)return `${value} B`;if(value<1024*1024)return `${(value/1024).toFixed(1)} KiB`;return `${(value/1024/1024).toFixed(1)} MiB`}
function fileStatusLabel(status:FileStatus){return ({UPLOADING:'上传中',AVAILABLE:'可用',RECYCLED:'回收站',DELETING:'删除中',DELETED:'已删除',FAILED:'失败'} as Record<FileStatus,string>)[status]||status}
watch([()=>props.projectId,()=>props.release],()=>{hydrate();directoryNames.value.clear();browseDirectory([])},{deep:true,immediate:true})
onBeforeUnmount(()=>{disposed=true;uploadSelectionController?.abort();generation++;saveGeneration++;filesController?.abort();saveController?.abort()})
defineExpose({form,persistedId,candidateCache,filePage,save,loadFiles,uploadedFile,selected,toggleFile,normalizePrimaryRole})
</script>

<style scoped>
.release-form{padding-top:4px}.form-grid{display:grid;grid-template-columns:1fr 1fr;gap:0 20px;margin-top:16px}.form-grid :deep(.el-select){width:100%}.file-picker{border:1px solid #d9e2ef;border-radius:8px;overflow:hidden}.file-picker>header{display:flex;align-items:center;flex-wrap:wrap;gap:10px;padding:14px 16px;background:#f6f9fd}.file-picker>header>div:first-child{margin-right:auto}.file-picker small{display:block;color:#708197;margin-top:4px}.release-browser{display:grid;grid-template-columns:minmax(0,1fr)}.release-browser.has-folder-tree{grid-template-columns:170px minmax(0,1fr)}.release-browser :deep(.project-tree){max-height:340px;overflow:auto}.release-directory-files{min-width:0}.directory-breadcrumb{display:flex;align-items:center;flex-wrap:wrap;gap:6px;min-height:40px;padding:0 12px;color:#64748b;border-bottom:1px solid #e5eaf1}.directory-breadcrumb :deep(.el-button){margin-left:0}.release-file-name{display:flex;align-items:flex-start;gap:8px}.release-file-name .el-icon{color:#2563eb;font-size:19px;margin-top:2px;flex-shrink:0}.release-file-name small{overflow-wrap:anywhere}.reference-tag{margin:2px 4px 2px 0}.pager{display:flex;justify-content:flex-end;padding:8px}.release-selected-files{border-top:1px solid #d9e2ef}.release-selected-files h3{font-size:14px;padding:10px 12px;margin:0;background:#f6f9fd}.actions{display:flex;justify-content:flex-end;gap:8px;margin-top:18px}@media(max-width:760px){.form-grid{grid-template-columns:1fr}.release-browser.has-folder-tree{grid-template-columns:minmax(0,1fr)}.release-browser :deep(.project-tree){max-height:170px;border-bottom:1px solid #dce4ef;border-right:0}}
</style>
