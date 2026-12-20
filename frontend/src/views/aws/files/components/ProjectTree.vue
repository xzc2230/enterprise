<template>
  <aside class="project-tree">
    <div class="panel-label">{{ directoriesOnly ? '项目目录' : '项目空间' }}</div>
    <el-select v-if="!directoriesOnly" :model-value="projectId" filterable placeholder="选择项目" class="project-select" @change="selectProject">
      <el-option v-for="project in projects" :key="project.id" :label="project.projectName" :value="project.id"><span>{{ project.projectName }}</span><small>{{ project.merchantNo }} / {{ project.projectCode }}</small></el-option>
    </el-select>
    <button v-if="activeProject" type="button" class="root-link" :class="{active: folderId===activeProject.rootFolderId && !recycle}" @click="selectRoot"><el-icon><FolderOpened /></el-icon><span>{{ directoriesOnly ? '项目根目录' : '全部文件' }}</span></button>
    <el-tree v-if="activeProject" ref="treeRef" :key="treeVersion" lazy :load="loadNode" node-key="id" :current-node-key="directoriesOnly ? folderId : undefined" :props="treeProps" highlight-current @node-click="selectFolder">
      <template #default="{ data }"><span class="folder-node"><el-icon><Folder /></el-icon>{{ data.folderName }}</span></template>
    </el-tree>
    <div class="tree-spacer" />
    <button v-if="activeProject && !directoriesOnly" class="root-link recycle" :class="{active:recycle}" @click="$emit('recycle')"><el-icon><Delete /></el-icon><span>回收站</span><small>保留 30 天</small></button>
    <RouterLink v-if="!directoriesOnly && auth.hasPermission('aws:storage:list')" class="settings-link" to="/aws/storage"><el-icon><Setting /></el-icon>存储设置</RouterLink>
  </aside>
</template>
<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import type { LoadFunction, TreeInstance } from 'element-plus'
import { listFolders } from '@/api/aws/folder'
import { useAuthStore } from '@/stores/auth'
import type { AwsFolder, AwsProject } from '@/types/aws'
const props=defineProps<{projects:AwsProject[];projectId?:number;folderId?:number;recycle?:boolean;directoriesOnly?:boolean;loadFolders?:typeof listFolders}>()
const emit=defineEmits<{project:[AwsProject];folder:[AwsFolder,AwsFolder[]];recycle:[]}>()
const auth=useAuthStore(),treeRef=ref<TreeInstance>(),treeVersion=ref(0)
let destroyed=false,generation=0
const controllers=new Set<AbortController>()
const activeProject=computed(()=>props.projects.find(x=>x.id===props.projectId))
const treeProps={label:'folderName',children:'children',isLeaf:(data:AwsFolder)=>data.status!=='ACTIVE'}
function selectProject(id:number){const project=props.projects.find(x=>x.id===id);if(project){abortLoads();treeVersion.value++;emit('project',project)}}
function selectRoot(){if(!activeProject.value)return;emit('folder',{id:activeProject.value.rootFolderId,projectId:activeProject.value.id,parentId:null,folderName:activeProject.value.projectName,depth:0,status:'ACTIVE'},[])}
function abortLoads(){generation++;controllers.forEach(controller=>controller.abort());controllers.clear()}
const loadNode:LoadFunction=async(node,resolve)=>{const project=activeProject.value;if(destroyed||!project)return resolve([]);const current=generation,controller=new AbortController();controllers.add(controller);const parentId=node.level===0?project.rootFolderId:(node.data as AwsFolder).id;try{const r=await (props.loadFolders??listFolders)(project.id,parentId,controller.signal);if(destroyed||current!==generation)return;resolve(r.data)}catch{if(!destroyed&&current===generation&&!controller.signal.aborted)resolve([])}finally{controllers.delete(controller)}}
function selectFolder(data:AwsFolder,node:{parent?:unknown}){const chain:AwsFolder[]=[];let cursor:any=node;while(cursor?.data?.id){chain.unshift(cursor.data as AwsFolder);cursor=cursor.parent}emit('folder',data,chain)}
watch(()=>props.projectId,()=>{abortLoads();treeVersion.value++})
onBeforeUnmount(()=>{destroyed=true;abortLoads()})
defineExpose({loadNode,selectProject})
</script>
<style scoped>
.project-tree{height:100%;display:flex;flex-direction:column;padding:18px 14px;background:#f4f7fb;border-right:1px solid #dce4ef;box-sizing:border-box}.panel-label{font-size:11px;font-weight:800;letter-spacing:.12em;color:#64748b;text-transform:uppercase;margin-bottom:10px}.project-select{width:100%;margin-bottom:14px}.project-select small{display:block;color:#94a3b8}.root-link{width:100%;border:0;background:transparent;display:flex;align-items:center;gap:8px;padding:10px;border-radius:6px;color:#334155;cursor:pointer;text-align:left}.root-link:hover,.root-link.active{background:#e6eefb;color:#1d4ed8}.root-link small{margin-left:auto;color:#94a3b8;font-size:11px}.folder-node{display:flex;align-items:center;gap:7px}.tree-spacer{flex:1}.recycle{color:#92400e}.settings-link{display:flex;align-items:center;gap:8px;padding:10px;color:#475569;text-decoration:none;border-top:1px solid #dce4ef;margin-top:6px}
</style>
