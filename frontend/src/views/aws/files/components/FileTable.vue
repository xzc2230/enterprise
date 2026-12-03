<template>
  <el-table v-loading="loading" :data="items" row-key="key" height="100%" scrollbar-always-on @selection-change="onSelection" @row-click="openRow">
    <el-table-column type="selection" width="42" :selectable="selectable" />
    <el-table-column label="名称" min-width="260"><template #default="{row}"><div class="name-cell"><el-icon :class="row.kind"><Folder v-if="row.kind==='folder'"/><Document v-else/></el-icon><div><strong>{{row.name}}</strong><small v-if="row.kind==='file'">{{row.file.contentType||'未知类型'}}</small><small v-else>文件夹</small></div></div></template></el-table-column>
    <el-table-column label="大小" width="110"><template #default="{row}">{{row.kind==='file'?formatSize(row.file.sizeBytes):'—'}}</template></el-table-column>
    <el-table-column label="状态" min-width="230"><template #default="{row}"><el-tag v-if="row.kind==='file'" size="small" :type="statusType(row.file.status)">{{uploadStatusText(row.file)}}</el-tag><small v-if="row.kind==='file'&&row.file.uploadProgress" class="progress-hint">{{uploadProgressText(row.file)}}</small></template></el-table-column>
    <el-table-column label="校验" min-width="130"><template #default="{row}"><code v-if="row.kind==='file'">{{shortHash(row.file.sha256)}}</code></template></el-table-column>
    <el-table-column label="操作" width="270"><template #default="{row}"><el-button link type="primary" @click.stop="openRow(row)">{{row.kind==='folder'?'打开':'详情'}}</el-button><template v-if="row.kind==='file'"><el-button v-if="row.file.status==='FAILED'&&row.file.failureKind==='UPLOAD'" v-hasPermi="['aws:file:upload']" link type="primary" @click.stop="emit('retry',row.file)">重新上传</el-button><el-button v-if="row.file.status==='FAILED'&&row.file.failureKind==='UPLOAD'" v-hasPermi="['aws:file:remove']" link type="danger" @click.stop="emit('dismiss',row.file)">移除记录</el-button><el-button v-if="row.file.status==='AVAILABLE'&&row.file.contentType?.startsWith('image/')" v-hasPermi="['aws:file:upload']" link type="primary" @click.stop="emit('replace',row.file)">更新图片</el-button><el-button v-if="canAbortTransfer(row.file)" v-hasPermi="['aws:file:upload']" link type="warning" @click.stop="emit('abort',row.file)">终止上传</el-button></template></template></el-table-column>
    <template #empty><el-empty description="当前目录没有文件"><span>可新建文件夹或上传文件</span></el-empty></template>
  </el-table>
</template>
<script setup lang="ts">
import { computed } from 'vue'
import { canAbortTransfer, uploadStatusText, uploadProgressText } from '../uploadProgress'
import type { AwsFileObject, AwsFolder, FileStatus } from '@/types/aws'
const props=defineProps<{folders:AwsFolder[];files:AwsFileObject[];loading?:boolean}>()
const emit=defineEmits<{folder:[AwsFolder];file:[AwsFileObject];selection:[AwsFileObject[]];abort:[AwsFileObject];retry:[AwsFileObject];replace:[AwsFileObject];dismiss:[AwsFileObject]}>()
type Row={key:string;kind:'folder';name:string;folder:AwsFolder}|{key:string;kind:'file';name:string;file:AwsFileObject}
const items=computed<Row[]>(()=>[...props.folders.map(folder=>({key:`d-${folder.id}`,kind:'folder' as const,name:folder.folderName,folder})),...props.files.map(file=>({key:`f-${file.id}`,kind:'file' as const,name:file.displayName,file}))])
function openRow(row:Row){row.kind==='folder'?emit('folder',row.folder):emit('file',row.file)}
function onSelection(rows:Row[]){emit('selection',rows.filter((x):x is Extract<Row,{kind:'file'}>=>x.kind==='file').map(x=>x.file))}
const selectable=(row:Row)=>row.kind==='file'&&(row.file.status==='AVAILABLE'||(row.file.status==='FAILED'&&row.file.failureKind==='UPLOAD'))
function formatSize(n:number|null){if(n==null)return'—';if(n<1024)return`${n} B`;if(n<1048576)return`${(n/1024).toFixed(1)} KB`;if(n<1073741824)return`${(n/1048576).toFixed(1)} MB`;return`${(n/1073741824).toFixed(2)} GB`}
const shortHash=(v?:string)=>v?`${v.slice(0,10)}…`:'—'
const statusType=(s:FileStatus)=>s==='AVAILABLE'?'success':s==='FAILED'?'danger':s==='UPLOADING'?'warning':'info'
</script>
<style scoped>
.progress-hint{display:block;color:#64748b;font-size:12px;line-height:1.5;margin-top:4px}.name-cell{display:flex;gap:10px;align-items:center}.name-cell .el-icon{font-size:20px}.name-cell .folder{color:#b45309}.name-cell .file{color:#2563eb}.name-cell strong,.name-cell small{display:block}.name-cell small{color:#94a3b8;margin-top:2px}code{font-size:11px;color:#475569}.el-empty span{color:#94a3b8;font-size:12px}
</style>
