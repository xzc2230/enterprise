<template>
  <aside class="project-tree">
    <div class="panel-label">项目空间</div>
    <el-select :model-value="projectId" filterable placeholder="选择项目" class="project-select" @change="selectProject">
      <el-option v-for="project in projects" :key="project.id" :label="project.projectName" :value="project.id"><span>{{ project.projectName }}</span><small>{{ project.merchantNo }} / {{ project.projectCode }}</small></el-option>
    </el-select>
    <button v-if="activeProject" class="root-link" :class="{active: folderId===activeProject.rootFolderId && !recycle}" @click="selectRoot"><el-icon><FolderOpened /></el-icon><span>全部文件</span></button>
    <el-tree v-if="activeProject" ref="treeRef" :key="treeVersion" lazy :load="loadNode" node-key="id" :props="treeProps" highlight-current @node-click="selectFolder">
      <template #default="{ data }"><span class="folder-node"><el-icon><Folder /></el-icon>{{ data.folderName }}</span></template>
    </el-tree>
    <div class="tree-spacer" />
    <button v-if="activeProject" class="root-link recycle" :class="{active:recycle}" @click="$emit('recycle')"><el-icon><Delete /></el-icon><span>回收站</span><small>保留 30 天</small></button>
    <router-link v-if="auth.hasPermission('aws:storage:list')" class="settings-link" to="/aws/storage"><el-icon><Setting /></el-icon>存储设置</router-link>
  </aside>
</template>
<script setup lang="ts">
import { computed, ref } from 'vue'
import type { LoadFunction, TreeInstance } from 'element-plus'
import { listFolders } from '@/api/aws/folder'
import { useAuthStore } from '@/stores/auth'
import type { AwsFolder, AwsProject } from '@/types/aws'
const props=defineProps<{projects:AwsProject[];projectId?:number;folderId?:number;recycle?:boolean}>()
const emit=defineEmits<{project:[AwsProject];folder:[AwsFolder,AwsFolder[]];recycle:[]}>()
const auth=useAuthStore(),treeRef=ref<TreeInstance>(),treeVersion=ref(0)
const activeProject=computed(()=>props.projects.find(x=>x.id===props.projectId))
const treeProps={label:'folderName',children:'children',isLeaf:(data:AwsFolder)=>data.status!=='ACTIVE'}
function selectProject(id:number){const project=props.projects.find(x=>x.id===id);if(project){treeVersion.value++;emit('project',project)}}
function selectRoot(){if(!activeProject.value)return;emit('folder',{id:activeProject.value.rootFolderId,projectId:activeProject.value.id,parentId:null,folderName:activeProject.value.projectName,depth:0,status:'ACTIVE'},[])}
const loadNode:LoadFunction=async(node,resolve)=>{if(!activeProject.value)return resolve([]);const parentId=node.level===0?activeProject.value.rootFolderId:(node.data as AwsFolder).id;const r=await listFolders(activeProject.value.id,parentId);resolve(r.data)}
function selectFolder(data:AwsFolder,node:{parent?:unknown}){const chain:AwsFolder[]=[];let cursor:any=node;while(cursor?.data?.id){chain.unshift(cursor.data as AwsFolder);cursor=cursor.parent}emit('folder',data,chain)}
</script>
<style scoped>
.project-tree{height:100%;display:flex;flex-direction:column;padding:18px 14px;background:#f4f7fb;border-right:1px solid #dce4ef;box-sizing:border-box}.panel-label{font-size:11px;font-weight:800;letter-spacing:.12em;color:#64748b;text-transform:uppercase;margin-bottom:10px}.project-select{width:100%;margin-bottom:14px}.project-select small{display:block;color:#94a3b8}.root-link{width:100%;border:0;background:transparent;display:flex;align-items:center;gap:8px;padding:10px;border-radius:6px;color:#334155;cursor:pointer;text-align:left}.root-link:hover,.root-link.active{background:#e6eefb;color:#1d4ed8}.root-link small{margin-left:auto;color:#94a3b8;font-size:11px}.folder-node{display:flex;align-items:center;gap:7px}.tree-spacer{flex:1}.recycle{color:#92400e}.settings-link{display:flex;align-items:center;gap:8px;padding:10px;color:#475569;text-decoration:none;border-top:1px solid #dce4ef;margin-top:6px}
</style>
