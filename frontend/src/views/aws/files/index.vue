<template>
  <div class="file-center">
    <ProjectTree :projects="projects" :project-id="project?.id" :folder-id="folder?.id" :recycle="recycleMode" @project="selectProject" @folder="selectFolder" @recycle="openRecycle" />
    <main class="file-workspace">
      <header class="workspace-head">
        <div class="breadcrumb"><button @click="selectRoot">{{project?.projectName||'请选择项目'}}</button><template v-for="item in crumbs" :key="item.id"><span>/</span><button @click="jumpTo(item)">{{item.folderName}}</button></template><span v-if="recycleMode">/ 回收站</span></div>
        <el-input v-if="!recycleMode" v-model="search" clearable placeholder="搜索当前目录文件" :prefix-icon="Search" class="search" @keyup.enter="searchFiles" @clear="searchFiles" />
      </header>
      <div v-if="project" class="toolbar">
        <template v-if="!recycleMode">
          <el-button v-hasPermi="['aws:file:upload']" type="primary" icon="Upload" @click="openUpload()">上传文件</el-button>
          <el-button v-if="folder" v-hasPermi="['aws:file:upload']" @click="openZipImport()">导入 ZIP</el-button>
          <el-button v-hasPermi="['aws:file:upload']" icon="FolderAdd" @click="folderDialog=true">新建文件夹</el-button>
          <el-button v-if="folder" v-hasPermi="['aws:file:list']" icon="CopyDocument" :disabled="!folderStoragePath" @click="copyCurrentDirectory">复制目录</el-button>
          <el-button v-if="folder" v-hasPermi="['aws:file:download']" icon="Download" :disabled="!folderStoragePath" :loading="exportingDirectory" @click="downloadCurrentDirectory">下载目录清单</el-button>
          <el-button v-if="folder&&folder.id!==project.rootFolderId" v-hasPermi="['aws:file:move']" icon="Edit" @click="renameCurrentFolder">重命名目录</el-button>
          <el-button v-if="folder&&folder.id!==project.rootFolderId" v-hasPermi="['aws:file:move']" @click="moveCurrentFolder">移动目录</el-button>
          <el-button v-if="folder&&folder.id!==project.rootFolderId" v-hasPermi="['aws:file:remove']" type="danger" plain @click="recycleCurrentFolder">永久删除目录</el-button>
          <el-button v-if="selected.length" v-hasPermi="['aws:file:remove']" type="danger" plain @click="batchRecycle">移除 {{selected.length}} 项</el-button>
        </template>
        <template v-else><span class="retention-note"><el-icon><Timer/></el-icon>历史回收记录可在到期前恢复。</span></template>
        <el-button circle icon="Refresh" class="refresh" @click="recycleMode?loadRecycle():loadContent()" />
      </div>
      <section v-if="project" class="table-zone">
        <div class="table-main"><FileTable v-if="!recycleMode" :folders="folders" :files="files" :loading="loading" @folder="openChild" @file="selectFile" @selection="selected=$event" @abort="abortSelectedUpload" @retry="openUpload($event)" @replace="replaceImage($event)" @dismiss="dismissFailedSelected" />
        <el-table v-else v-loading="loading" :data="recycled" height="100%" scrollbar-always-on>
          <el-table-column label="名称" prop="name" min-width="260"><template #default="{row}"><strong>{{row.name}}</strong><small>{{row.kind==='FILE'?'文件':'文件夹'}}</small></template></el-table-column>
          <el-table-column label="回收时间" min-width="170"><template #default="{row}">{{formatDate(row.recycledAt)}}</template></el-table-column><el-table-column label="自动清理" min-width="170"><template #default="{row}">{{formatDate(row.purgeAfter)}}</template></el-table-column>
          <el-table-column label="操作" width="100"><template #default="{row}"><el-button v-hasPermi="['aws:file:restore']" link type="primary" @click="restore(row)">恢复</el-button></template></el-table-column>
        </el-table></div>
        <pagination v-if="!recycleMode&&fileTotal>0" v-model:page="filePage" v-model:limit="pageSize" :total="fileTotal" @pagination="loadContent"/>
        <pagination v-if="recycleMode&&recycleTotal>0" v-model:page="recyclePage" v-model:limit="pageSize" :total="recycleTotal" @pagination="loadRecycle"/>
      </section>
      <el-empty v-else description="从左侧选择一个项目开始维护目录" />
    </main>
    <FileDetail :file="detail" :bill="bill" :can-view-bill="auth.hasPermission('aws:bill:list')" @rename="renameSelected" @move="moveSelected" @recycle="recycleSelected" @retry="openUpload($event)" @replace="replaceImage($event)" @dismiss="dismissFailedSelected" />

    <el-dialog v-model="folderDialog" title="新建文件夹" width="420px"><el-input v-model="folderName" placeholder="文件夹名称" maxlength="120" @keyup.enter="addFolder"/><template #footer><el-button @click="folderDialog=false">取消</el-button><el-button type="primary" @click="addFolder">创建</el-button></template></el-dialog>
    <el-dialog v-model="moveDialog" title="选择目标文件夹" width="460px"><el-tree :key="moveTreeVersion" lazy :load="loadMoveTree" :props="{label:'folderName'}" highlight-current @node-click="moveTarget=$event"/><template #footer><el-button @click="moveDialog=false">取消</el-button><el-button type="primary" :disabled="!moveTarget" @click="confirmMove">移动到此目录</el-button></template></el-dialog>
    <el-drawer v-model="uploadOpen" :title="replaceUpload?'更新图片':uploadTarget?'重新上传':'上传到当前目录'" size="480px"><MultipartUploader :project-id="project?.id" :folder-id="folder?.id" :target="uploadTarget" :replace="replaceUpload" :retry-source-id="retrySourceId" @completed="uploadCompleted" @failed="uploadFailed" @directories-changed="loadContent" /></el-drawer>
    <el-drawer v-model="zipImportOpen" title="导入 ZIP" size="min(500px, 100vw)">
      <ZipImporter v-if="zipTarget" :key="`${zipTarget.projectId}:${zipTarget.parentId}`" :active="zipImportOpen"
        v-bind="zipTarget" @resume-selected="rememberLocation" @completed="refreshZipTarget" @open-folder="openImportedFolder" />
    </el-drawer>
  </div>
</template>
<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Search } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox, type LoadFunction } from 'element-plus'
import ProjectTree from './components/ProjectTree.vue'
import FileTable from './components/FileTable.vue'
import FileDetail from './components/FileDetail.vue'
import MultipartUploader from './components/MultipartUploader.vue'
import ZipImporter from './components/ZipImporter.vue'
import { displayDirectoryPath, listDirectoryPaths } from './directoryManifest'
import { createFileOperationId } from './createFileOperationId'
import { listProjects } from '@/api/aws/project'
import { latestMonthlyBill } from '@/api/aws/billing'
import { abortUploadForFile } from '@/api/aws/upload'
import { createFolder, getFolderStoragePath, listFolders, moveFolder, recycleFolder, renameFolder, restoreFolder } from '@/api/aws/folder'
import { getFile, listFiles, listRecycleBin, moveFile, recycleFile, renameFile, restoreFile, dismissFailedFile } from '@/api/aws/file'
import type { AwsBillSummary, AwsFileDetail, AwsFileObject, AwsFolder, AwsProject, RecycleEntry } from '@/types/aws'
import { useAuthStore } from '@/stores/auth'

const auth=useAuthStore(),projects=ref<AwsProject[]>([]),project=ref<AwsProject>(),folder=ref<AwsFolder>(),crumbs=ref<AwsFolder[]>([]),folders=ref<AwsFolder[]>([]),files=ref<AwsFileObject[]>([]),detail=ref<AwsFileDetail>(),bill=ref<AwsBillSummary>(),selected=ref<AwsFileObject[]>([]),recycled=ref<RecycleEntry[]>([])
const router=useRouter()
const uploadTarget=ref<AwsFileObject>(),replaceUpload=ref(false),retrySourceId=ref<number>()
const zipImportOpen=ref(false)
const zipTarget=ref<{projectId:number;parentId:number;targetLabel:string;resumeZipId?:string}>()
let uploadRefresh:ReturnType<typeof setTimeout>|undefined

onBeforeUnmount(()=>clearTimeout(uploadRefresh))
async function openUpload(target?:AwsFileObject){
  retrySourceId.value=undefined
  if(target){
    const existing=files.value.find(file=>file.id!==target.id&&file.folderId===target.folderId&&file.displayName===target.displayName&&['AVAILABLE','UPLOADING'].includes(file.status))
    if(existing?.status==='UPLOADING'){ElMessage.warning('同名文件正在上传，请先终止该上传');return}
    if(existing){
      if(existing.contentType?.startsWith('image/')){
        try{await ElMessageBox.confirm(`已有同名可用图片「${existing.displayName}」。是否更新该图片？校验成功后将移除原失败记录。`,'重新上传',{type:'warning'})}catch{return}
        await replaceImage(existing,target.id);return
      }
      const name=await promptName('重新上传名称',target.displayName);if(!name||name===target.displayName){ElMessage.warning('请使用不同的文件名');return}
      uploadTarget.value={...target,displayName:name}
    }else uploadTarget.value=target
    retrySourceId.value=target.id
  }else uploadTarget.value=undefined
  replaceUpload.value=false;uploadOpen.value=true
}
async function replaceImage(target:AwsFileObject,failedSource?:number){const response=await getFile(target.id);if(response.data.references.length){ElMessage.warning('该图片已被发布单引用，请重命名失败记录后重新上传');return}uploadTarget.value=target;retrySourceId.value=failedSource;replaceUpload.value=true;uploadOpen.value=true}
async function dismissFailedSelected(value:AwsFileObject){await ElMessageBox.confirm(`移除「${value.displayName}」的上传失败记录？后台清理和审计信息会保留。`,'移除失败记录',{type:'warning'});await dismissFailedFile(value.id);invalidateDetail();ElMessage.success('失败记录已移除');await loadContent()}
const loading=ref(false),recycleMode=ref(false),search=ref(''),folderDialog=ref(false),folderName=ref(''),uploadOpen=ref(false),moveDialog=ref(false),moveTarget=ref<AwsFolder>(),moving=ref<{kind:'file'|'folder';id:number}>(),filePage=ref(1),recyclePage=ref(1),pageSize=ref(50),fileTotal=ref(0),recycleTotal=ref(0)
const folderStoragePath=ref('')
const exportingDirectory=ref(false)
let directoryExportController:AbortController|undefined
watch([project,folder,recycleMode],async ([currentProject,currentFolder,inRecycleBin],_previous,onCleanup)=>{
  folderStoragePath.value=''
  if(!currentProject||!currentFolder||currentFolder.projectId!==currentProject.id||inRecycleBin)return
  const controller=new AbortController()
  onCleanup(()=>controller.abort())
  try {
    const {data}=await getFolderStoragePath(currentProject.id,currentFolder.id,controller.signal)
    if(!controller.signal.aborted)folderStoragePath.value=data
  } catch {
    // Request failures are shown by the shared API error handler.
  }
})

async function copyCurrentDirectory(){
  const path=displayDirectoryPath(folderStoragePath.value)
  if(!path)return
  try {
    await navigator.clipboard.writeText(path)
    ElMessage.success('S3 目录已复制')
  } catch {
    await ElMessageBox.alert(path,'手动复制 S3 目录',{confirmButtonText:'关闭'}).catch(()=>{})
  }
}

async function downloadCurrentDirectory(){
  const currentFolder=folder.value
  const path=folderStoragePath.value
  if(!currentFolder||!path||exportingDirectory.value)return
  const controller=new AbortController()
  directoryExportController=controller
  exportingDirectory.value=true
  try {
    const paths=await listDirectoryPaths(currentFolder.projectId,currentFolder.id,path,controller.signal)
    if(controller.signal.aborted)return
    const blob=new Blob(['\uFEFF',paths.join('\r\n'),'\r\n'],{type:'text/plain;charset=utf-8'})
    const url=URL.createObjectURL(blob)
    const anchor=document.createElement('a')
    anchor.href=url
    anchor.download=`${currentFolder.folderName}-目录清单.txt`
    anchor.rel='noopener'
    document.body.append(anchor)
    try {
      anchor.click()
    } finally {
      anchor.remove()
      setTimeout(()=>URL.revokeObjectURL(url),0)
    }
  } catch {
    if(!controller.signal.aborted)ElMessage.error('目录清单下载失败，请重试')
  } finally {
    directoryExportController=undefined
    exportingDirectory.value=false
  }
}
onBeforeUnmount(()=>directoryExportController?.abort())

watch([files,recycleMode,selected],()=>{clearTimeout(uploadRefresh);if(!recycleMode.value&&!selected.value.length&&files.value.some(file=>file.status==='UPLOADING'))uploadRefresh=setTimeout(()=>{void loadContent()},5000)})
const moveTreeVersion=ref(0),moveTreeControllers=new Set<AbortController>()
let requestedDetailId:number|undefined
let destroyed=false,projectGeneration=0,contentGeneration=0,detailGeneration=0,billGeneration=0,moveTreeGeneration=0,projectController:AbortController|undefined,contentController:AbortController|undefined,detailController:AbortController|undefined,billController:AbortController|undefined,recycleController:AbortController|undefined
async function loadProjects(){
  const generation=++projectGeneration
  projectController?.abort()
  const controller=new AbortController()
  projectController=controller
  try {
    const {data}=await listProjects({page:1,pageSize:200},controller.signal)
    if(destroyed||generation!==projectGeneration)return
    projects.value=data.items
    if(project.value||!projects.value.length)return
    const query=router.currentRoute.value.query
    const selected=projects.value.find(item=>String(item.id)===query.projectId)
    const destination=selected??projects.value[0]
    const path=selected?await restoreFolderTrail(selected,query.folderId,query.folderTrail,controller.signal):[]
    if(destroyed||generation!==projectGeneration||project.value)return
    const task=typeof query.zipTaskId==='string'&&/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(query.zipTaskId)?query.zipTaskId:undefined
    const resume=task&&selected&&String(path?.at(-1)?.id??selected.rootFolderId)===query.folderId?task:undefined
    selectProject(destination,path??[],resume)
    if(resume&&auth.hasPermission('aws:file:upload'))openZipImport(resume)
    else if(task)ElMessage.warning('无法恢复该 ZIP 任务的原目录或权限')
  }catch{if(!controller.signal.aborted&&!destroyed)projects.value=[]}
}

async function restoreFolderTrail(current:AwsProject,target:unknown,trail:unknown,signal:AbortSignal){
  if(typeof target!=='string'||target===String(current.rootFolderId))return []
  const ids=typeof trail==='string'?trail.split('.'): [target]
  if(ids.length>64||ids.at(-1)!==target||ids.some(id=>!/^[1-9]\d*$/.test(id)))return undefined
  const path:AwsFolder[]=[]
  let parent=current.rootFolderId
  try{
    for(const id of ids){
      const {data}=await listFolders(current.id,parent,signal)
      const child=data.find(item=>String(item.id)===id&&item.projectId===current.id&&item.parentId===parent)
      if(!child)return undefined
      path.push(child)
      parent=child.id
    }
    return path
  }catch{return undefined}
}

function rememberLocation(zipTaskId?:string){
  const route=router.currentRoute.value
  if(route.path!=='/aws/files'||!project.value||!folder.value)return
  const query={...route.query,projectId:String(project.value.id),folderId:String(folder.value.id),
    folderTrail:crumbs.value.length?crumbs.value.map(item=>item.id).join('.'):undefined,zipTaskId}
  void router.replace({path:route.path,query,hash:route.hash})
}
function rootFor(p:AwsProject):AwsFolder{return{id:p.rootFolderId,projectId:p.id,parentId:null,folderName:p.projectName,depth:0,status:'ACTIVE'}}
function invalidateDetail(){requestedDetailId=undefined;detailGeneration++;detailController?.abort();detail.value=undefined}
function invalidateMoveTree(){moveTreeGeneration++;moveTreeVersion.value++;moveTreeControllers.forEach(controller=>controller.abort());moveTreeControllers.clear()}
function selectProject(p:AwsProject,path:AwsFolder[]=[],resumeZipId?:string){if(destroyed)return;invalidateMoveTree();project.value=p;folder.value=path.at(-1)??rootFor(p);crumbs.value=path;recycleMode.value=false;invalidateDetail();filePage.value=1;rememberLocation(resumeZipId);void loadContent();void loadBill(p.id)}
function selectRoot(){if(project.value)selectFolder(rootFor(project.value),[])}
function selectFolder(value:AwsFolder,path:AwsFolder[]){folder.value=value;crumbs.value=path.filter(x=>x.id!==project.value?.rootFolderId);recycleMode.value=false;invalidateDetail();filePage.value=1;rememberLocation();void loadContent()}
function openChild(value:AwsFolder){selectFolder(value,[...crumbs.value,value])}
function openZipImport(resumeZipId?:string){
  if(!project.value||!folder.value)return
  zipTarget.value={projectId:project.value.id,parentId:folder.value.id,
    targetLabel:[project.value.projectName,...crumbs.value.map(item=>item.folderName)].join(' / '),resumeZipId}
  zipImportOpen.value=true
}
async function refreshZipTarget(){
  if(!recycleMode.value&&project.value?.id===zipTarget.value?.projectId&&folder.value?.id===zipTarget.value?.parentId)await loadContent()
}
async function openImportedFolder(id:number){
  await refreshZipTarget()
  const imported=folders.value.find(item=>item.id===id&&item.parentId===folder.value?.id)
  if(imported){zipImportOpen.value=false;openChild(imported)}
  else ElMessage.warning('该版本目录已移动或不可用')
}
function jumpTo(value:AwsFolder){const index=crumbs.value.findIndex(x=>x.id===value.id);selectFolder(value,crumbs.value.slice(0,index+1))}
async function loadContent(){if(destroyed||!project.value||!folder.value)return;const selectedDetailGeneration=detailGeneration,selectedDetailId=detail.value?.id;const generation=++contentGeneration;contentController?.abort();recycleController?.abort();const controller=new AbortController();contentController=controller;loading.value=true;try{const projectId=project.value.id,folderId=folder.value.id;const [d,f]=await Promise.all([listFolders(projectId,folderId,controller.signal),listFiles({projectId,folderId,search:search.value||undefined,page:filePage.value,pageSize:pageSize.value},controller.signal)]);if(destroyed||generation!==contentGeneration)return;folders.value=d.data;files.value=f.data.items;fileTotal.value=f.data.total;selected.value=[];if(detailGeneration===selectedDetailGeneration&&requestedDetailId===selectedDetailId&&detail.value?.id===selectedDetailId&&detail.value?.status==='UPLOADING'){const updated=f.data.items.find(item=>item.id===selectedDetailId);if(updated){if(updated.status!==detail.value.status||updated.uploadProgress?.phase!==detail.value.uploadProgress?.phase)void selectFile(updated,true);else detail.value={...detail.value,uploadProgress:updated.uploadProgress}}}}catch{if(!controller.signal.aborted&&!destroyed&&generation===contentGeneration){folders.value=[];files.value=[];fileTotal.value=0}}finally{if(!destroyed&&generation===contentGeneration)loading.value=false}}
function searchFiles(){filePage.value=1;void loadContent()}
async function selectFile(value:AwsFileObject,background=false){if(destroyed)return;requestedDetailId=value.id;const generation=++detailGeneration;detailController?.abort();const controller=new AbortController();detailController=controller;try{const response=await (background?getFile(value.id,controller.signal,true):getFile(value.id,controller.signal));if(!destroyed&&generation===detailGeneration)detail.value=response.data}catch{if(!background&&!controller.signal.aborted&&!destroyed&&generation===detailGeneration)detail.value=undefined}}
function openRecycle(){recycleMode.value=true;invalidateDetail();crumbs.value=[];recyclePage.value=1;void loadRecycle()}
async function loadRecycle(){if(destroyed||!project.value)return;const generation=++contentGeneration;recycleController?.abort();contentController?.abort();const controller=new AbortController();recycleController=controller;loading.value=true;try{const result=await listRecycleBin({projectId:project.value.id,page:recyclePage.value,pageSize:pageSize.value},controller.signal);if(destroyed||generation!==contentGeneration)return;recycled.value=result.data.items;recycleTotal.value=result.data.total}catch{if(!controller.signal.aborted&&!destroyed&&generation===contentGeneration){recycled.value=[];recycleTotal.value=0}}finally{if(!destroyed&&generation===contentGeneration)loading.value=false}}
async function loadBill(projectId:number){if(destroyed)return;bill.value=undefined;billController?.abort();const generation=++billGeneration;if(!auth.hasPermission('aws:bill:list'))return;const controller=new AbortController();billController=controller;try{const result=await latestMonthlyBill(projectId,controller.signal);if(!destroyed&&generation===billGeneration)bill.value=result.data.items[0]}catch{if(!controller.signal.aborted&&!destroyed&&generation===billGeneration)bill.value=undefined}}
async function addFolder(){if(!project.value||!folder.value||!folderName.value.trim())return;await createFolder({projectId:project.value.id,parentId:folder.value.id,folderName:folderName.value.trim()});folderDialog.value=false;folderName.value='';ElMessage.success('文件夹已创建');await loadContent()}
async function renameCurrentFolder(){if(!folder.value)return;const name=await promptName('重命名目录',folder.value.folderName);if(!name)return;await renameFolder(folder.value.id,name);folder.value={...folder.value,folderName:name};ElMessage.success('目录已重命名');await loadContent()}
function beginMove(value:{kind:'file'|'folder';id:number}){invalidateMoveTree();moving.value=value;moveTarget.value=undefined;moveDialog.value=true}
function moveCurrentFolder(){if(folder.value)beginMove({kind:'folder',id:folder.value.id})}
async function recycleCurrentFolder(){
  const current=folder.value
  if(!current)return
  await ElMessageBox.confirm(`永久删除目录「${current.folderName}」及其文件？S3 清理完成后无法恢复。`,'永久删除目录',{type:'warning'})
  await recycleFolder(current.id,createFileOperationId(),true)
  ElMessage.success('已提交永久删除，后台正在清理 S3')
  selectRoot()
}
async function renameSelected(value:AwsFileObject){const name=await promptName('重命名文件',value.displayName);if(!name)return;await renameFile(value.id,name);ElMessage.success('文件已重命名');detail.value=undefined;await loadContent()}
function moveSelected(value:AwsFileObject){beginMove({kind:'file',id:value.id})}
async function recycleSelected(value:AwsFileObject){
  await ElMessageBox.confirm(`永久删除「${value.displayName}」及其 S3 对象？此操作无法恢复。`,'永久删除文件',{type:'warning'})
  await recycleFile(value.id,createFileOperationId(),true)
  ElMessage.success('已提交永久删除，后台正在清理 S3')
  detail.value=undefined
  await loadContent()
}
async function abortSelectedUpload(value:AwsFileObject){await ElMessageBox.confirm(`终止「${value.displayName}」的上传会话？之后需重新选择本地文件上传。`,'终止上传',{type:'warning'});await abortUploadForFile(value.id,crypto.randomUUID());ElMessage.success('上传已终止，可重新选择文件');detail.value=undefined;await loadContent()}
async function batchRecycle(){
  const items=[...selected.value]
  await ElMessageBox.confirm(`处理选中的 ${items.length} 项？可用文件将从 S3 永久删除，上传失败项将移除记录并继续后台清理。`,'批量移除',{type:'warning'})
  try {
    for(const item of items){
      if(item.status==='FAILED'&&item.failureKind==='UPLOAD')await dismissFailedFile(item.id)
      else await recycleFile(item.id,createFileOperationId(),true)
    }
    ElMessage.success('已提交移除请求')
  } finally {
    invalidateDetail()
    await loadContent()
  }
}
async function restore(item:RecycleEntry){if(!project.value)return;if(item.kind==='FILE')await restoreFile(item.id,{recycleBatchId:item.recycleBatchId,targetFolderId:project.value.rootFolderId});else await restoreFolder(item.id,{recycleBatchId:item.recycleBatchId,parentId:project.value.rootFolderId});ElMessage.success('已恢复到项目根目录');await loadRecycle()}
async function promptName(title:string,value:string){try{return (await ElMessageBox.prompt('请输入新名称',title,{inputValue:value,inputPattern:/\S+/,inputErrorMessage:'名称不能为空'})).value.trim()}catch{return''}}
const loadMoveTree:LoadFunction=async(node,resolve)=>{const currentProject=project.value;if(destroyed||!currentProject)return resolve([]);if(node.level===0)return resolve([rootFor(currentProject)]);const current=moveTreeGeneration,controller=new AbortController();moveTreeControllers.add(controller);try{const r=await listFolders(currentProject.id,(node.data as AwsFolder).id,controller.signal);if(destroyed||current!==moveTreeGeneration)return;resolve(r.data)}catch{if(!destroyed&&current===moveTreeGeneration&&!controller.signal.aborted)resolve([])}finally{moveTreeControllers.delete(controller)}}
async function confirmMove(){if(!moving.value||!moveTarget.value)return;if(moving.value.kind==='file')await moveFile(moving.value.id,moveTarget.value.id);else await moveFolder(moving.value.id,moveTarget.value.id);moveDialog.value=false;detail.value=undefined;ElMessage.success('已移动到目标目录');if(moving.value.kind==='folder')selectRoot();else await loadContent()}
function uploadCompleted(file:AwsFileObject){if(file.status==='UPLOADING')ElMessage.info('文件已上传，正在进行服务端校验');else if(file.status==='AVAILABLE')ElMessage.success('文件上传完成');void loadContent()}
function uploadFailed(value:{fileName:string;message:string}){ElMessage.error(`${value.fileName}：${value.message}`);void loadContent()}
const formatDate=(v:string)=>new Intl.DateTimeFormat('zh-CN',{dateStyle:'medium',timeStyle:'short'}).format(new Date(v))
defineExpose({openUpload,replaceImage,uploadTarget,replaceUpload,retrySourceId,uploadOpen,selectProject,selectFolder,openChild,selectFile,openRecycle,recycleSelected,abortSelectedUpload,restore,loadMoveTree,invalidateMoveTree,crumbs,files,detail,recycleMode,moveDialog})
onMounted(loadProjects)
watch(moveDialog,open=>{if(!open)invalidateMoveTree()})
onBeforeUnmount(()=>{destroyed=true;projectGeneration++;contentGeneration++;detailGeneration++;billGeneration++;invalidateMoveTree();projectController?.abort();contentController?.abort();detailController?.abort();billController?.abort();recycleController?.abort()})
</script>
<style scoped>
.file-center{height:calc(100vh - 100px);min-height:360px;box-sizing:border-box;display:grid;grid-template-columns:240px minmax(520px,1fr) 300px;grid-template-rows:minmax(0,1fr);border:1px solid #dce4ef;border-radius:8px;overflow:hidden;background:#fff}
.file-workspace{min-width:0;min-height:0;overflow:hidden;display:flex;flex-direction:column}
.workspace-head{min-height:64px;flex-shrink:0;display:flex;align-items:center;justify-content:space-between;padding:0 18px;border-bottom:1px solid #e5eaf1}
.breadcrumb{display:flex;align-items:center;gap:6px;color:#94a3b8;min-width:0}
.breadcrumb button{border:0;background:transparent;color:#334155;cursor:pointer;white-space:nowrap}
.search{width:260px}
.toolbar{flex-shrink:0;display:flex;flex-wrap:wrap;align-items:center;gap:8px;padding:10px 18px;border-bottom:1px solid #e5eaf1}
.refresh{margin-left:auto}
.retention-note{display:flex;align-items:center;gap:6px;color:#92400e;font-size:13px}
.table-zone{flex:1;min-height:0;overflow:hidden;padding:0 10px;display:flex;flex-direction:column}
.table-main{flex:1;min-height:0;overflow:hidden}
.table-zone :deep(.pagination-wrap){flex-shrink:0;margin-top:0;padding:12px 0}
.table-zone small{display:block;color:#94a3b8;margin-top:3px}
@media(max-width:1150px){
  .file-center{grid-template-columns:220px minmax(480px,1fr);grid-template-rows:auto auto;height:auto}
  .file-center>:last-child{grid-column:1/-1;min-height:360px}
  .file-workspace{height:calc(100vh - 100px);min-height:360px}
}
@media(max-width:760px){
  .file-center{display:block}
  .file-center>:first-child{height:320px}
  .workspace-head{align-items:flex-start;gap:10px;padding:12px;flex-direction:column}
  .search{width:100%}
}
</style>
