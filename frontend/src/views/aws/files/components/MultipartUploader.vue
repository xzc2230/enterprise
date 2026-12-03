<template>
  <div class="uploader">
    <el-alert v-if="target" :title="replace ? `更新「${target.displayName}」：请选择相同类型的图片，校验成功后替换` : `重新上传「${target.displayName}」：请选择原文件`" type="info" :closable="false" />
    <el-upload drag :multiple="!target" :accept="replace ? target?.contentType || undefined : undefined" :auto-upload="false" :show-file-list="false" :on-change="choose" :disabled="!projectId||!folderId">
      <el-icon class="upload-icon"><UploadFilled /></el-icon><div>拖入文件，或点击选择</div><small>16 MiB 分片 · 每个文件最多 3 路并发 · 分片失败最多重试 3 次</small>
    </el-upload>
    <div v-for="task in tasks" :key="task.key" class="upload-row">
      <div class="upload-meta"><strong>{{task.file.name}}</strong><span>{{task.message}}</span></div>
      <el-progress :percentage="task.percent" :status="task.status==='failed'?'exception':task.status==='done'?'success':undefined" />
      <div class="upload-actions"><el-button v-if="task.status==='failed'" link type="primary" @click="retry(task)">重新上传</el-button><el-button v-if="task.status==='uploading'" link @click="pause(task)">暂停</el-button><el-button v-if="task.status==='paused'" link type="primary" @click="resume(task)">继续</el-button><el-button v-if="!['done','failed','canceled','canceling'].includes(task.status)" link type="danger" @click="cancel(task)">取消</el-button></div>
    </div>
  </div>
</template>
<script setup lang="ts">
import { onBeforeUnmount, reactive, ref } from 'vue'
import type { UploadFile } from 'element-plus'
import { createSHA256 } from 'hash-wasm'
import { abortUpload, completeUpload, initiateUpload, signUploadPart } from '@/api/aws/upload'
import type { AwsFileObject, UploadObservation } from '@/types/aws'

const PART_SIZE=16*1024*1024, HASH_CHUNK_SIZE=4*1024*1024, MAX_WORKERS=3, MAX_ATTEMPTS=3
const props=defineProps<{projectId?:number;folderId?:number;target?:AwsFileObject;replace?:boolean;retrySourceId?:number}>()
const emit=defineEmits<{completed:[AwsFileObject];failed:[{fileName:string;message:string}];progress:[{fileName:string;percent:number}]}>()
type Status='hashing'|'uploading'|'paused'|'canceling'|'done'|'failed'|'canceled'
interface Task{key:string;file:File;projectId:number;folderId:number;displayName:string;replaceFileId?:number;retryFileId?:number;status:Status;percent:number;message:string;fileId?:number;uploadId?:string;sha256?:string;paused:boolean;canceled:boolean;stopping:boolean;completionStarted:boolean;controllers:Set<AbortController>;resumeWaiters:(()=>void)[];observations:UploadObservation[];abortPromise?:Promise<boolean>;cancelPromise?:Promise<void>}
const tasks=ref<Task[]>([])
function addTask(file:File,projectId:number,folderId:number,displayName:string,replaceFileId?:number,retryFileId?:number){const task=reactive<Task>({key:crypto.randomUUID(),file,projectId,folderId,displayName,replaceFileId,retryFileId,status:'hashing',percent:0,message:'分块计算完整性摘要',paused:false,canceled:false,stopping:false,completionStarted:false,controllers:new Set(),resumeWaiters:[],observations:[]});tasks.value.unshift(task);void run(task)}
function choose(upload:UploadFile){if(!upload.raw||!props.projectId||!props.folderId)return;addTask(upload.raw,props.target?.projectId||props.projectId,props.target?.folderId||props.folderId,props.target?.displayName||upload.raw.name,props.replace?props.target?.id:undefined,props.retrySourceId)}
function retry(task:Task){addTask(task.file,task.projectId,task.folderId,task.displayName,task.replaceFileId,task.retryFileId)}
async function sha256(task:Task){const hasher=await createSHA256();hasher.init();for(let offset=0;offset<task.file.size;offset+=HASH_CHUNK_SIZE){if(task.canceled)throw new Error('上传已取消');const bytes=new Uint8Array(await task.file.slice(offset,Math.min(offset+HASH_CHUNK_SIZE,task.file.size)).arrayBuffer());if(task.canceled)throw new Error('上传已取消');hasher.update(bytes);await new Promise<void>(resolve=>setTimeout(resolve,0))}return hasher.digest()}
async function run(task:Task){try{
  task.sha256=await sha256(task);if(task.canceled){await finalizeCancel(task);return}
  const started=(await initiateUpload({projectId:task.projectId,folderId:task.folderId,displayName:task.displayName,contentType:task.file.type||'application/octet-stream',sizeBytes:task.file.size,sha256:task.sha256,...(task.replaceFileId?{replaceFileId:task.replaceFileId}:{}),...(task.retryFileId?{retryFileId:task.retryFileId}:{})},task.key)).data
  task.fileId=started.fileId;task.uploadId=started.uploadId;if(task.canceled){await finalizeCancel(task);return}if(started.partSizeBytes!==PART_SIZE)throw new Error('服务端分片配置不兼容')
  task.status='uploading';task.message='上传中'
  const count=Math.max(1,Math.ceil(task.file.size/PART_SIZE)),queue=Array.from({length:count},(_,i)=>i+1),completed:{partNumber:number;etag:string}[]=[]
  let terminal:unknown
  const worker=async()=>{while(queue.length&&!task.canceled&&!task.stopping){await waitIfPaused(task);if(task.canceled||task.stopping)return;const partNumber=queue.shift();if(!partNumber)return;try{completed.push(await uploadPart(task,partNumber));task.percent=Math.round(completed.length/count*100);emit('progress',{fileName:task.file.name,percent:task.percent})}catch(error){if(!task.canceled&&!terminal){terminal=error;task.stopping=true;task.controllers.forEach(x=>x.abort());task.resumeWaiters.splice(0).forEach(x=>x())}return}}}
  await Promise.allSettled(Array.from({length:Math.min(MAX_WORKERS,count)},worker));if(task.canceled){await finalizeCancel(task);return}if(terminal){await finishFailure(task,terminal,true);return}
  completed.sort((a,b)=>a.partNumber-b.partNumber)
  task.completionStarted=true
  const result=(await completeUpload(started.uploadId,{sha256:task.sha256,parts:completed,results:task.observations},`${task.key}-complete`)).data
  task.status='done';task.percent=100;task.message=result.status==='UPLOADING'?'服务端正在确认对象':'上传完成';emit('completed',result)
}catch(error){if(task.canceled){await finalizeCancel(task);return}await finishFailure(task,error,Boolean(task.fileId)&&!task.completionStarted)}}
async function uploadPart(task:Task,partNumber:number){let last:unknown
  for(let attempt=1;attempt<=MAX_ATTEMPTS;attempt++){await waitIfPaused(task);if(task.canceled||task.stopping)throw new Error('上传已停止');const signed=(await signUploadPart(task.uploadId!,partNumber,task.observations.splice(0))).data;if(task.canceled||task.stopping)throw new Error('上传已停止');const controller=new AbortController();task.controllers.add(controller)
    try{const start=(partNumber-1)*PART_SIZE,end=Math.min(task.file.size,start+PART_SIZE);const response=await fetch(signed.url,{method:'PUT',body:task.file.slice(start,end),signal:controller.signal});if(!response.ok)throw new Error(`分片 ${partNumber} 上传失败`);const etag=response.headers.get('etag');if(!etag)throw new Error('存储服务未返回 ETag');task.observations.push({attemptId:signed.attemptId,partNumber,outcome:'SUCCEEDED'});return{partNumber,etag}}
    catch(error){last=error;task.observations.push({attemptId:signed.attemptId,partNumber,outcome:'FAILED'});if(task.canceled||task.stopping)throw error;if(task.paused){await waitIfPaused(task);attempt--}else if(attempt<MAX_ATTEMPTS){task.message=`分片 ${partNumber} 重试 ${attempt}/${MAX_ATTEMPTS}`}}
    finally{task.controllers.delete(controller)}
  }throw last instanceof Error?last:new Error(`分片 ${partNumber} 上传失败`)
}
function waitIfPaused(task:Task){if(!task.paused)return Promise.resolve();return new Promise<void>(resolve=>task.resumeWaiters.push(resolve))}
function pause(task:Task){task.paused=true;task.status='paused';task.message='已暂停';task.controllers.forEach(x=>x.abort())}
function resume(task:Task){task.paused=false;task.status='uploading';task.message='上传中';task.resumeWaiters.splice(0).forEach(x=>x())}
async function abortSession(task:Task){if(!task.fileId)return true;if(!task.abortPromise)task.abortPromise=abortUpload(task.uploadId!,task.observations.splice(0),`${task.key}-abort`).then(()=>true).catch(()=>false);return task.abortPromise}
function finalizeCancel(task:Task){if(!task.cancelPromise)task.cancelPromise=(async()=>{const cleaned=await abortSession(task);if(cleaned){task.status='canceled';task.message='已取消'}else{task.status='failed';task.message='取消失败，存储会话清理未确认';emit('failed',{fileName:task.file.name,message:task.message})}})();return task.cancelPromise}
async function finishFailure(task:Task,error:unknown,abort:boolean){const base=error instanceof Error?error.message:'上传未能完成';const cleaned=abort?await abortSession(task):true;task.status='failed';task.message=cleaned?base:`${base}；存储会话清理未确认`;emit('failed',{fileName:task.file.name,message:task.message})}
const terminal=(task:Task)=>['done','failed','canceled'].includes(task.status)
function stopTask(task:Task){if(terminal(task)||task.status==='canceling')return;task.canceled=true;task.stopping=true;task.paused=false;task.status='canceling';task.message='正在取消';task.controllers.forEach(x=>x.abort());task.resumeWaiters.splice(0).forEach(x=>x());if(task.fileId)void finalizeCancel(task)}
async function cancel(task:Task){stopTask(task);if(task.fileId)await finalizeCancel(task)}
onBeforeUnmount(()=>tasks.value.filter(task=>!terminal(task)).forEach(stopTask))
defineExpose({choose,retry,pause,resume,cancel,tasks})
</script>
<style scoped>
.uploader{padding:12px}.upload-icon{font-size:32px;color:#2563eb}.uploader small{display:block;color:#94a3b8;margin-top:6px}.upload-row{position:relative;padding:12px 0;border-bottom:1px solid #e5eaf1}.upload-meta{display:flex;justify-content:space-between;gap:12px;margin-bottom:6px}.upload-meta strong{overflow:hidden;text-overflow:ellipsis}.upload-meta span{color:#64748b;font-size:12px}.upload-actions{display:flex;justify-content:flex-end}
</style>
