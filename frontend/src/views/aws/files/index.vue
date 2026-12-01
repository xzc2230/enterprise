<template>
  <div class="file-center">
    <ProjectTree :projects="projects" :project-id="project?.id" :folder-id="folder?.id" :recycle="recycleMode" @project="selectProject" @folder="selectFolder" @recycle="openRecycle" />
    <main class="file-workspace">
      <header class="workspace-head">
        <div class="breadcrumb"><button @click="selectRoot">{{project?.projectName||'请选择项目'}}</button><template v-for="item in crumbs" :key="item.id"><span>/</span><button @click="jumpTo(item)">{{item.folderName}}</button></template><span v-if="recycleMode">/ 回收站</span></div>
        <el-input v-if="!recycleMode" v-model="search" clearable placeholder="搜索当前目录文件" :prefix-icon="Search" class="search" @keyup.enter="loadContent" @clear="loadContent" />
      </header>
      <div v-if="project" class="toolbar">
        <template v-if="!recycleMode">
          <el-button v-hasPermi="['aws:file:upload']" type="primary" icon="Upload" @click="uploadOpen=true">上传文件</el-button>
          <el-button v-hasPermi="['aws:file:upload']" icon="FolderAdd" @click="folderDialog=true">新建文件夹</el-button>
          <el-button v-if="folder&&folder.id!==project.rootFolderId" v-hasPermi="['aws:file:move']" icon="Edit" @click="renameCurrentFolder">重命名目录</el-button>
          <el-button v-if="folder&&folder.id!==project.rootFolderId" v-hasPermi="['aws:file:move']" @click="moveCurrentFolder">移动目录</el-button>
          <el-button v-if="folder&&folder.id!==project.rootFolderId" v-hasPermi="['aws:file:remove']" type="danger" plain @click="recycleCurrentFolder">回收目录</el-button>
          <el-button v-if="selected.length" v-hasPermi="['aws:file:remove']" type="danger" plain @click="batchRecycle">回收 {{selected.length}} 项</el-button>
        </template>
        <template v-else><span class="retention-note"><el-icon><Timer/></el-icon>到期后系统自动清理；有发布引用的文件不能回收。</span></template>
        <el-button circle icon="Refresh" class="refresh" @click="recycleMode?loadRecycle():loadContent()" />
      </div>
      <section v-if="project" class="table-zone">
        <FileTable v-if="!recycleMode" :folders="folders" :files="files" :loading="loading" @folder="openChild" @file="selectFile" @selection="selected=$event" />
        <el-table v-else v-loading="loading" :data="recycled" height="100%">
          <el-table-column label="名称" prop="name" min-width="260"><template #default="{row}"><strong>{{row.name}}</strong><small>{{row.kind==='FILE'?'文件':'文件夹'}}</small></template></el-table-column>
          <el-table-column label="回收时间" min-width="170"><template #default="{row}">{{formatDate(row.recycledAt)}}</template></el-table-column><el-table-column label="自动清理" min-width="170"><template #default="{row}">{{formatDate(row.purgeAfter)}}</template></el-table-column>
          <el-table-column label="操作" width="100"><template #default="{row}"><el-button v-hasPermi="['aws:file:restore']" link type="primary" @click="restore(row)">恢复</el-button></template></el-table-column>
        </el-table>
      </section>
      <el-empty v-else description="从左侧选择一个项目开始维护目录" />
    </main>
    <FileDetail :file="detail" @rename="renameSelected" @move="moveSelected" @recycle="recycleSelected" />

    <el-dialog v-model="folderDialog" title="新建文件夹" width="420px"><el-input v-model="folderName" placeholder="文件夹名称" maxlength="120" @keyup.enter="addFolder"/><template #footer><el-button @click="folderDialog=false">取消</el-button><el-button type="primary" @click="addFolder">创建</el-button></template></el-dialog>
    <el-dialog v-model="moveDialog" title="选择目标文件夹" width="460px"><el-tree lazy :load="loadMoveTree" :props="{label:'folderName'}" highlight-current @node-click="moveTarget=$event"/><template #footer><el-button @click="moveDialog=false">取消</el-button><el-button type="primary" :disabled="!moveTarget" @click="confirmMove">移动到此目录</el-button></template></el-dialog>
    <el-drawer v-model="uploadOpen" title="上传到当前目录" size="480px"><MultipartUploader :project-id="project?.id" :folder-id="folder?.id" @completed="uploadCompleted" @failed="uploadFailed" /></el-drawer>
  </div>
</template>
<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { Search } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox, type LoadFunction } from 'element-plus'
import ProjectTree from './components/ProjectTree.vue'
import FileTable from './components/FileTable.vue'
import FileDetail from './components/FileDetail.vue'
import MultipartUploader from './components/MultipartUploader.vue'
import { listProjects } from '@/api/aws/project'
import { createFolder, listFolders, moveFolder, recycleFolder, renameFolder, restoreFolder } from '@/api/aws/folder'
import { getFile, listFiles, listRecycleBin, moveFile, recycleFile, renameFile, restoreFile } from '@/api/aws/file'
import type { AwsFileDetail, AwsFileObject, AwsFolder, AwsProject, RecycleEntry } from '@/types/aws'

const projects=ref<AwsProject[]>([]),project=ref<AwsProject>(),folder=ref<AwsFolder>(),crumbs=ref<AwsFolder[]>([]),folders=ref<AwsFolder[]>([]),files=ref<AwsFileObject[]>([]),detail=ref<AwsFileDetail>(),selected=ref<AwsFileObject[]>([]),recycled=ref<RecycleEntry[]>([])
const loading=ref(false),recycleMode=ref(false),search=ref(''),folderDialog=ref(false),folderName=ref(''),uploadOpen=ref(false),moveDialog=ref(false),moveTarget=ref<AwsFolder>(),moving=ref<{kind:'file'|'folder';id:number}>()
async function loadProjects(){const r=await listProjects({page:1,pageSize:200});projects.value=r.data.items;if(!project.value&&projects.value.length)selectProject(projects.value[0])}
function rootFor(p:AwsProject):AwsFolder{return{id:p.rootFolderId,projectId:p.id,parentId:null,folderName:p.projectName,depth:0,status:'ACTIVE'}}
function selectProject(p:AwsProject){project.value=p;folder.value=rootFor(p);crumbs.value=[];recycleMode.value=false;detail.value=undefined;void loadContent()}
function selectRoot(){if(project.value)selectFolder(rootFor(project.value),[])}
function selectFolder(value:AwsFolder,path:AwsFolder[]){folder.value=value;crumbs.value=path.filter(x=>x.id!==project.value?.rootFolderId);recycleMode.value=false;detail.value=undefined;void loadContent()}
function openChild(value:AwsFolder){folder.value=value;crumbs.value=[...crumbs.value,value];detail.value=undefined;void loadContent()}
function jumpTo(value:AwsFolder){const index=crumbs.value.findIndex(x=>x.id===value.id);selectFolder(value,crumbs.value.slice(0,index+1))}
async function loadContent(){if(!project.value||!folder.value)return;loading.value=true;try{const [d,f]=await Promise.all([listFolders(project.value.id,folder.value.id),listFiles({projectId:project.value.id,folderId:folder.value.id,search:search.value||undefined,page:1,pageSize:200})]);folders.value=d.data;files.value=f.data.items;selected.value=[]}finally{loading.value=false}}
async function selectFile(value:AwsFileObject){detail.value=(await getFile(value.id)).data}
function openRecycle(){recycleMode.value=true;detail.value=undefined;crumbs.value=[];void loadRecycle()}
async function loadRecycle(){if(!project.value)return;loading.value=true;try{recycled.value=(await listRecycleBin({projectId:project.value.id,page:1,pageSize:200})).data.items}finally{loading.value=false}}
async function addFolder(){if(!project.value||!folder.value||!folderName.value.trim())return;await createFolder({projectId:project.value.id,parentId:folder.value.id,folderName:folderName.value.trim()});folderDialog.value=false;folderName.value='';ElMessage.success('文件夹已创建');await loadContent()}
async function renameCurrentFolder(){if(!folder.value)return;const name=await promptName('重命名目录',folder.value.folderName);if(!name)return;await renameFolder(folder.value.id,name);folder.value={...folder.value,folderName:name};ElMessage.success('目录已重命名');await loadContent()}
function moveCurrentFolder(){if(!folder.value)return;moving.value={kind:'folder',id:folder.value.id};moveTarget.value=undefined;moveDialog.value=true}
async function recycleCurrentFolder(){if(!folder.value)return;await ElMessageBox.confirm(`将目录「${folder.value.folderName}」及其内容移入回收站？`,'引用保护',{type:'warning'});await recycleFolder(folder.value.id,crypto.randomUUID());ElMessage.success('目录已移入回收站');selectRoot()}
async function renameSelected(value:AwsFileObject){const name=await promptName('重命名文件',value.displayName);if(!name)return;await renameFile(value.id,name);ElMessage.success('文件已重命名');detail.value=undefined;await loadContent()}
function moveSelected(value:AwsFileObject){moving.value={kind:'file',id:value.id};moveTarget.value=undefined;moveDialog.value=true}
async function recycleSelected(value:AwsFileObject){await ElMessageBox.confirm(`将「${value.displayName}」移入回收站？文件将在 30 天后清理。`,'引用保护',{type:'warning'});await recycleFile(value.id,crypto.randomUUID());ElMessage.success('文件已移入回收站');detail.value=undefined;await loadContent()}
async function batchRecycle(){await ElMessageBox.confirm(`将选中的 ${selected.value.length} 个文件移入回收站？`,'批量回收',{type:'warning'});for(const item of selected.value)await recycleFile(item.id,crypto.randomUUID());ElMessage.success('所选文件已移入回收站');await loadContent()}
async function restore(item:RecycleEntry){if(!project.value)return;if(item.kind==='FILE')await restoreFile(item.id,{recycleBatchId:item.recycleBatchId,targetFolderId:project.value.rootFolderId});else await restoreFolder(item.id,{recycleBatchId:item.recycleBatchId,parentId:project.value.rootFolderId});ElMessage.success('已恢复到项目根目录');await loadRecycle()}
async function promptName(title:string,value:string){try{return (await ElMessageBox.prompt('请输入新名称',title,{inputValue:value,inputPattern:/\S+/,inputErrorMessage:'名称不能为空'})).value.trim()}catch{return''}}
const loadMoveTree:LoadFunction=async(node,resolve)=>{if(!project.value)return resolve([]);if(node.level===0)return resolve([rootFor(project.value)]);const r=await listFolders(project.value.id,(node.data as AwsFolder).id);resolve(r.data)}
async function confirmMove(){if(!moving.value||!moveTarget.value)return;if(moving.value.kind==='file')await moveFile(moving.value.id,moveTarget.value.id);else await moveFolder(moving.value.id,moveTarget.value.id);moveDialog.value=false;detail.value=undefined;ElMessage.success('已移动到目标目录');if(moving.value.kind==='folder')selectRoot();else await loadContent()}
function uploadCompleted(){ElMessage.success('文件上传完成');void loadContent()}
function uploadFailed(value:{fileName:string;message:string}){ElMessage.error(`${value.fileName}：${value.message}`)}
const formatDate=(v:string)=>new Intl.DateTimeFormat('zh-CN',{dateStyle:'medium',timeStyle:'short'}).format(new Date(v))
defineExpose({selectProject,selectFolder,openChild,selectFile,openRecycle,recycleSelected,restore,crumbs,detail,recycleMode})
onMounted(loadProjects)
</script>
<style scoped>
.file-center{height:calc(100vh - 96px);min-height:620px;display:grid;grid-template-columns:240px minmax(520px,1fr) 300px;border:1px solid #dce4ef;border-radius:8px;overflow:hidden;background:#fff}.file-workspace{min-width:0;display:flex;flex-direction:column}.workspace-head{min-height:64px;display:flex;align-items:center;justify-content:space-between;padding:0 18px;border-bottom:1px solid #e5eaf1}.breadcrumb{display:flex;align-items:center;gap:6px;color:#94a3b8;min-width:0}.breadcrumb button{border:0;background:transparent;color:#334155;cursor:pointer;white-space:nowrap}.search{width:260px}.toolbar{display:flex;align-items:center;gap:8px;padding:10px 18px;border-bottom:1px solid #e5eaf1}.refresh{margin-left:auto}.retention-note{display:flex;align-items:center;gap:6px;color:#92400e;font-size:13px}.table-zone{flex:1;min-height:0;padding:0 10px}.table-zone small{display:block;color:#94a3b8;margin-top:3px}@media(max-width:1150px){.file-center{grid-template-columns:220px minmax(480px,1fr);height:auto}.file-center>:last-child{grid-column:1/-1;min-height:360px}.file-workspace{min-height:620px}}@media(max-width:760px){.file-center{display:block}.file-center>:first-child{height:320px}.workspace-head{align-items:flex-start;gap:10px;padding:12px;flex-direction:column}.search{width:100%}}
</style>
