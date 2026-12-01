<template>
  <div class="uploader">
    <el-upload drag multiple :auto-upload="false" :show-file-list="false" :on-change="choose" :disabled="!projectId||!folderId">
      <el-icon class="upload-icon"><UploadFilled /></el-icon><div>拖入文件，或点击选择</div><small>16 MiB 分片 · 每个文件最多 3 路并发 · 失败自动重试 3 次</small>
    </el-upload>
    <div v-for="task in tasks" :key="task.key" class="upload-row">
      <div class="upload-meta"><strong>{{task.file.name}}</strong><span>{{task.message}}</span></div>
      <el-progress :percentage="task.percent" :status="task.status==='failed'?'exception':task.status==='done'?'success':undefined" />
      <div class="upload-actions"><el-button v-if="task.status==='uploading'" link @click="pause(task)">暂停</el-button><el-button v-if="task.status==='paused'" link type="primary" @click="resume(task)">继续</el-button><el-button v-if="!['done','failed','canceled'].includes(task.status)" link type="danger" @click="cancel(task)">取消</el-button></div>
    </div>
  </div>
</template>
<script setup lang="ts">
import { ref } from 'vue'
import type { UploadFile } from 'element-plus'
import { abortUpload, completeUpload, initiateUpload, signUploadPart } from '@/api/aws/upload'
import type { AwsFileObject, UploadObservation } from '@/types/aws'

const PART_SIZE=16*1024*1024, MAX_WORKERS=3, MAX_ATTEMPTS=3
const props=defineProps<{projectId?:number;folderId?:number}>()
const emit=defineEmits<{completed:[AwsFileObject];failed:[{fileName:string;message:string}];progress:[{fileName:string;percent:number}]}>()
type Status='hashing'|'uploading'|'paused'|'done'|'failed'|'canceled'
interface Task{key:string;file:File;status:Status;percent:number;message:string;fileId?:number;sha256?:string;paused:boolean;canceled:boolean;controllers:Set<AbortController>;resumeWaiters:(()=>void)[];observations:UploadObservation[]}
const tasks=ref<Task[]>([])
function choose(upload:UploadFile){if(!upload.raw||!props.projectId||!props.folderId)return;const task:Task={key:crypto.randomUUID(),file:upload.raw,status:'hashing',percent:0,message:'计算完整性摘要',paused:false,canceled:false,controllers:new Set(),resumeWaiters:[],observations:[]};tasks.value.unshift(task);void run(task)}
async function sha256(file:File){const digest=await crypto.subtle.digest('SHA-256',await file.arrayBuffer());return Array.from(new Uint8Array(digest),b=>b.toString(16).padStart(2,'0')).join('')}
async function run(task:Task){try{
  task.sha256=await sha256(task.file);if(task.canceled)return
  const started=(await initiateUpload({projectId:props.projectId!,folderId:props.folderId!,displayName:task.file.name,contentType:task.file.type||'application/octet-stream',sizeBytes:task.file.size,sha256:task.sha256},task.key)).data
  task.fileId=started.fileId;if(started.partSizeBytes!==PART_SIZE)throw new Error('服务端分片配置不兼容')
  task.status='uploading';task.message='上传中'
  const count=Math.max(1,Math.ceil(task.file.size/PART_SIZE)),queue=Array.from({length:count},(_,i)=>i+1),completed:{partNumber:number;etag:string}[]=[]
  const worker=async()=>{while(queue.length&&!task.canceled){await waitIfPaused(task);if(task.canceled)return;const partNumber=queue.shift();if(!partNumber)return;completed.push(await uploadPart(task,partNumber));task.percent=Math.round(completed.length/count*100);emit('progress',{fileName:task.file.name,percent:task.percent})}}
  await Promise.all(Array.from({length:Math.min(MAX_WORKERS,count)},worker));if(task.canceled)return
  completed.sort((a,b)=>a.partNumber-b.partNumber)
  const result=(await completeUpload(started.fileId,{sha256:task.sha256,parts:completed,results:task.observations},`${task.key}-complete`)).data
  task.status='done';task.percent=100;task.message=result.status==='UPLOADING'?'服务端正在确认对象':'上传完成';emit('completed',result)
}catch(error){if(task.canceled)return;task.status='failed';task.message=error instanceof Error?error.message:'上传未能完成';emit('failed',{fileName:task.file.name,message:task.message})}}
async function uploadPart(task:Task,partNumber:number){let last:unknown
  for(let attempt=1;attempt<=MAX_ATTEMPTS;attempt++){await waitIfPaused(task);if(task.canceled)throw new Error('上传已取消');const signed=(await signUploadPart(task.fileId!,partNumber,task.observations.splice(0))).data;const controller=new AbortController();task.controllers.add(controller)
    try{const start=(partNumber-1)*PART_SIZE,end=Math.min(task.file.size,start+PART_SIZE);const response=await fetch(signed.url,{method:'PUT',body:task.file.slice(start,end),signal:controller.signal});if(!response.ok)throw new Error(`分片 ${partNumber} 上传失败`);const etag=response.headers.get('etag');if(!etag)throw new Error('存储服务未返回 ETag');task.observations.push({attemptId:signed.attemptId,partNumber,outcome:'SUCCEEDED'});return{partNumber,etag}}
    catch(error){last=error;task.observations.push({attemptId:signed.attemptId,partNumber,outcome:'FAILED'});if(task.paused){await waitIfPaused(task);attempt--}else if(attempt<MAX_ATTEMPTS){task.message=`分片 ${partNumber} 重试 ${attempt}/${MAX_ATTEMPTS}`}}
    finally{task.controllers.delete(controller)}
  }throw last instanceof Error?last:new Error(`分片 ${partNumber} 上传失败`)
}
function waitIfPaused(task:Task){if(!task.paused)return Promise.resolve();return new Promise<void>(resolve=>task.resumeWaiters.push(resolve))}
function pause(task:Task){task.paused=true;task.status='paused';task.message='已暂停';task.controllers.forEach(x=>x.abort())}
function resume(task:Task){task.paused=false;task.status='uploading';task.message='上传中';task.resumeWaiters.splice(0).forEach(x=>x())}
async function cancel(task:Task){task.canceled=true;task.status='canceled';task.message='已取消';task.controllers.forEach(x=>x.abort());task.resumeWaiters.splice(0).forEach(x=>x());if(task.fileId)await abortUpload(task.fileId,task.observations.splice(0),`${task.key}-abort`).catch(()=>undefined)}
defineExpose({choose,pause,resume,cancel,tasks})
</script>
<style scoped>
.uploader{padding:12px}.upload-icon{font-size:32px;color:#2563eb}.uploader small{display:block;color:#94a3b8;margin-top:6px}.upload-row{position:relative;padding:12px 0;border-bottom:1px solid #e5eaf1}.upload-meta{display:flex;justify-content:space-between;gap:12px;margin-bottom:6px}.upload-meta strong{overflow:hidden;text-overflow:ellipsis}.upload-meta span{color:#64748b;font-size:12px}.upload-actions{display:flex;justify-content:flex-end}
</style>
