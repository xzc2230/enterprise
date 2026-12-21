<template>
  <div class="uploader">
    <el-alert v-if="target" :title="replace ? `更新「${target.displayName}」：请选择相同类型的图片，校验成功后替换` : `重新上传「${target.displayName}」：请选择原文件`" type="info" :closable="false" />
    <el-upload drag :multiple="!target" :accept="replace ? target?.contentType || undefined : undefined" :auto-upload="false" :show-file-list="false" :on-change="choose" :disabled="!projectId||!folderId">
      <el-icon class="upload-icon"><UploadFilled /></el-icon><div>拖入文件，或点击选择</div><small>16 MiB 分片 · 每个文件最多 3 路并发 · 分片失败最多重试 3 次</small>
    </el-upload>
    <div v-if="!target" class="directory-upload">
      <el-button icon="FolderOpened" :loading="directoryBusy" :disabled="!projectId||!folderId" @click="chooseDirectory">选择文件夹</el-button>
      <input ref="directoryInput" type="file" webkitdirectory multiple hidden @change="chooseDirectoryFiles">
      <small>小文件最多 4 路并发 · 同名且 SHA-256 一致的可用文件自动跳过</small>
      <small v-if="directoryMessage" role="status">{{directoryMessage}}</small>
      <small v-for="failure in directoryFailures" :key="failure.path" class="directory-error">{{failure.path}} {{failure.message}}</small>
    </div>
    <div v-for="task in tasks" :key="task.key" class="upload-row">
      <div class="upload-meta"><strong :title="task.relativePath||task.file.name">{{task.relativePath||task.file.name}}</strong><span>{{task.message}}</span></div>
      <el-progress :percentage="task.percent" :status="task.status==='failed'?'exception':task.status==='done'?'success':undefined" />
      <div class="upload-actions"><el-button v-if="canRetryConfirmation(task)" link type="primary" @click="retryConfirmation(task)">重试确认</el-button><el-button v-if="task.status==='failed'" link type="primary" @click="retry(task)">重新上传</el-button><el-button v-if="task.status==='uploading'" link @click="pause(task)">暂停</el-button><el-button v-if="task.status==='paused'" link type="primary" @click="resume(task)">继续</el-button><el-button v-if="!task.completionStarted&&!['done','failed','canceled','canceling'].includes(task.status)" link type="danger" @click="cancel(task)">取消</el-button></div>
    </div>
  </div>
</template>
<script setup lang="ts">
import { onBeforeUnmount, reactive, ref } from 'vue'
import type { UploadFile } from 'element-plus'
import { createSHA256 } from 'hash-wasm'
import { abortUpload, completeUpload, initiateUpload, signUploadPart } from '@/api/aws/upload'
import { getFile } from '@/api/aws/file'
import { prepareDirectoryUploads, readDirectory, selectedDirectories, type UploadDirectory, type UploadDirectoryHandle } from '../directoryUpload'
import { uploadProgressText } from '../uploadProgress'
import type { AwsFileObject, UploadInitiated, UploadObservation } from '@/types/aws'

const PART_SIZE=16*1024*1024, HASH_CHUNK_SIZE=4*1024*1024, MAX_WORKERS=3, MAX_ATTEMPTS=3
const DIRECT_PUT_LIMIT=8*1024*1024, MAX_DIRECTORY_UPLOADS=4, MAX_LARGE_DIRECTORY_UPLOADS=2
const props=defineProps<{projectId?:number;folderId?:number;target?:AwsFileObject;replace?:boolean;retrySourceId?:number}>()
const emit=defineEmits<{completed:[AwsFileObject];failed:[{fileName:string;message:string}];progress:[{fileName:string;percent:number}];directoriesChanged:[]}>()
type Status='queued'|'hashing'|'uploading'|'paused'|'canceling'|'confirming'|'verifying'|'done'|'failed'|'canceled'
interface Task{completionPayload?:Parameters<typeof completeUpload>[1];confirmationUncertain?:boolean;confirmingRequest?:boolean;verificationStartedAt?:number;pollTimer?:ReturnType<typeof setTimeout>;clockTimer?:ReturnType<typeof setInterval>;pollController?:AbortController;progressFile?:AwsFileObject;pollError?:boolean;key:string;file:File;projectId:number;folderId:number;displayName:string;relativePath?:string;replaceFileId?:number;retryFileId?:number;status:Status;percent:number;message:string;fileId?:number;uploadId?:string;sha256?:string;paused:boolean;canceled:boolean;stopping:boolean;completionStarted:boolean;controllers:Set<AbortController>;resumeWaiters:(()=>void)[];observations:UploadObservation[];abortPromise?:Promise<boolean>;cancelPromise?:Promise<void>}
let disposed=false
const tasks=ref<Task[]>([])
const directoryInput=ref<HTMLInputElement>()
const directoryBusy=ref(false)
const directoryMessage=ref('')
const directoryFailures=ref<{path:string;message:string}[]>([])
const directoryQueue:Task[]=[]
let directoryController:AbortController|undefined
let directoryTransfers=0
let largeDirectoryTransfers=0

function startDirectoryTransfers(){
  while(!disposed&&directoryTransfers<MAX_DIRECTORY_UPLOADS&&directoryQueue.length){
    const index=directoryQueue.findIndex(task=>task.canceled || task.file.size<=DIRECT_PUT_LIMIT || largeDirectoryTransfers<MAX_LARGE_DIRECTORY_UPLOADS)
    if(index===-1)return
    const [task]=directoryQueue.splice(index,1)
    if(task.canceled)continue
    const large=task.file.size>DIRECT_PUT_LIMIT
    directoryTransfers++
    if(large)largeDirectoryTransfers++
    task.status='hashing'
    task.message='分块计算完整性摘要'
    void run(task).finally(()=>{
      directoryTransfers--
      if(large)largeDirectoryTransfers--
      startDirectoryTransfers()
    })
  }
}

function addTask(file:File,projectId:number,folderId:number,displayName:string,replaceFileId?:number,retryFileId?:number,relativePath?:string){
  const task=reactive<Task>({key:crypto.randomUUID(),file,projectId,folderId,displayName,relativePath,replaceFileId,retryFileId,
    status:relativePath?'queued':'hashing',percent:0,message:relativePath?'等待上传':'分块计算完整性摘要',
    paused:false,canceled:false,stopping:false,completionStarted:false,controllers:new Set(),resumeWaiters:[],observations:[]})
  tasks.value.unshift(task)
  if(relativePath){
    directoryQueue.push(task)
    startDirectoryTransfers()
  }else void run(task)
}

function chooseDirectory(){
  const picker=(window as Window&{showDirectoryPicker?:()=>Promise<UploadDirectoryHandle>}).showDirectoryPicker
  if(!picker){directoryInput.value?.click();return}
  void queueDirectories(async signal=>[await readDirectory(await picker.call(window),signal)])
}

function chooseDirectoryFiles(event:Event){
  const input=event.target as HTMLInputElement
  const files=Array.from(input.files??[])
  input.value=''
  if(files.length)void queueDirectories(()=>selectedDirectories(files))
}

async function queueDirectories(load:(signal:AbortSignal)=>UploadDirectory[]|Promise<UploadDirectory[]>){
  const {projectId,folderId,target}=props
  if(disposed||directoryBusy.value||target||!projectId||!folderId)return
  const controller=new AbortController()
  directoryController=controller
  directoryBusy.value=true
  directoryMessage.value='正在读取本地目录'
  directoryFailures.value=[]
  let folderCount=0,fileCount=0
  try {
    const directories=await load(controller.signal)
    controller.signal.throwIfAborted()
    directoryMessage.value='正在准备 S3 目录'
    await prepareDirectoryUploads(directories,projectId,folderId,controller.signal,(directory,destination,path)=>{
      folderCount++
      fileCount+=directory.files.length
      for(const file of directory.files)addTask(file,projectId,destination,file.name,undefined,undefined,path+file.name)
    },(path,error)=>{
      directoryFailures.value.push({path,message:error instanceof Error?error.message:'目录创建失败'})
    })
    directoryMessage.value=`已准备 ${folderCount} 个目录，${fileCount} 个文件已加入上传队列`
  } catch(error){
    if(!controller.signal.aborted)directoryMessage.value=error instanceof Error&&error.name!=='AbortError'?error.message:''
  } finally {
    directoryBusy.value=false
    directoryController=undefined
    if(!disposed&&folderCount)emit('directoriesChanged')
  }
}

function choose(upload:UploadFile){if(!upload.raw||!props.projectId||!props.folderId)return;addTask(upload.raw,props.target?.projectId||props.projectId,props.target?.folderId||props.folderId,props.target?.displayName||upload.raw.name,props.replace?props.target?.id:undefined,props.retrySourceId)}
function retry(task:Task){
  const failedFileId=task.relativePath?task.fileId??task.retryFileId:task.retryFileId
  addTask(task.file,task.projectId,task.folderId,task.displayName,task.replaceFileId,failedFileId,task.relativePath)
}
async function sha256(task:Task){const hasher=await createSHA256();hasher.init();for(let offset=0;offset<task.file.size;offset+=HASH_CHUNK_SIZE){if(task.canceled)throw new Error('上传已取消');const bytes=new Uint8Array(await task.file.slice(offset,Math.min(offset+HASH_CHUNK_SIZE,task.file.size)).arrayBuffer());if(task.canceled)throw new Error('上传已取消');hasher.update(bytes);await new Promise<void>(resolve=>setTimeout(resolve,0))}return hasher.digest()}
async function run(task:Task){try{
  task.sha256=await sha256(task);if(task.canceled){await finalizeCancel(task);return}
  const started=(await initiateUpload({projectId:task.projectId,folderId:task.folderId,displayName:task.displayName,contentType:task.file.type||'application/octet-stream',sizeBytes:task.file.size,sha256:task.sha256,...(task.relativePath?{directoryUpload:true}:{}),...(task.replaceFileId?{replaceFileId:task.replaceFileId}:{}),...(task.retryFileId?{retryFileId:task.retryFileId}:{})},task.key)).data
  task.fileId=started.fileId;task.uploadId=started.uploadId
  if(task.canceled){await finalizeCancel(task);return}
  if(started.mode==='SKIPPED'){
    task.status='done';task.percent=100;task.message='已跳过 · 同名文件的 SHA-256 一致'
    return
  }
  task.status='uploading';task.message='上传中'
  if(started.mode==='PUT'){
    await uploadDirect(task,started.put)
    if(task.canceled){await finalizeCancel(task);return}
    await confirmTransferred(task,[])
    return
  }
  if(started.partSizeBytes!==PART_SIZE)throw new Error('服务端分片配置不兼容')
  const count=Math.max(1,Math.ceil(task.file.size/PART_SIZE)),queue=Array.from({length:count},(_,i)=>i+1),completed:{partNumber:number;etag:string}[]=[]
  let partFailure:unknown
  const worker=async()=>{while(queue.length&&!task.canceled&&!task.stopping){await waitIfPaused(task);if(task.canceled||task.stopping)return;const partNumber=queue.shift();if(!partNumber)return;try{completed.push(await uploadPart(task,partNumber));task.percent=Math.round(completed.length/count*100);emit('progress',{fileName:task.file.name,percent:task.percent})}catch(error){if(!task.canceled&&!partFailure){partFailure=error;task.stopping=true;task.controllers.forEach(x=>x.abort());task.resumeWaiters.splice(0).forEach(x=>x())}return}}}
  await Promise.allSettled(Array.from({length:Math.min(MAX_WORKERS,count)},worker));if(task.canceled){await finalizeCancel(task);return}if(partFailure){await finishFailure(task,partFailure,true);return}
  completed.sort((a,b)=>a.partNumber-b.partNumber)
  await confirmTransferred(task,completed)
}catch(error){if(task.completionStarted){if(!disposed){task.status='verifying';task.confirmationUncertain=true;task.pollError=true;updateMessage(task);void poll(task)}return}if(task.canceled){await finalizeCancel(task);return}await finishFailure(task,error,Boolean(task.uploadId)&&!task.completionStarted)}}
async function confirmTransferred(task:Task,parts:{partNumber:number;etag:string}[]){
  task.completionStarted=true;task.status='confirming';task.verificationStartedAt=Date.now();task.message='上传已完成 · 正在确认对象';startClock(task)
  task.completionPayload={sha256:task.sha256!,parts,results:[...task.observations]}
  await confirmCompletion(task)
}
async function uploadDirect(task:Task,put:Extract<UploadInitiated,{mode:'PUT'}>['put']){
  for(let attempt=1;attempt<=MAX_ATTEMPTS;attempt++){
    await waitIfPaused(task)
    if(task.canceled)throw new Error('上传已取消')
    const controller=new AbortController()
    task.controllers.add(controller)
    try{
      const response=await fetch(put.url,{method:'PUT',body:task.file,headers:put.headers,signal:controller.signal})
      // A previous request may have succeeded despite losing its response. Confirm the stored checksum.
      if(response.ok || response.status===412){
        task.percent=100
        emit('progress',{fileName:task.file.name,percent:100})
        return
      }
      if(response.status!==409 && response.status!==429 && response.status<500)
        throw new Error(`S3 直传失败（HTTP ${response.status}）`)
      if(attempt===MAX_ATTEMPTS)throw new Error(`S3 直传失败（HTTP ${response.status}）`)
    }catch(error){
      if(task.canceled)throw error
      if(task.paused){attempt--;continue}
      if(!(error instanceof TypeError)||attempt===MAX_ATTEMPTS)throw error
    }finally{task.controllers.delete(controller)}
    task.message=`S3 直传重试 ${attempt}/${MAX_ATTEMPTS}`
  }
}
async function uploadPart(task:Task,partNumber:number){let last:unknown
  for(let attempt=1;attempt<=MAX_ATTEMPTS;attempt++){await waitIfPaused(task);if(task.canceled||task.stopping)throw new Error('上传已停止');const signed=(await signUploadPart(task.uploadId!,partNumber,task.observations.splice(0))).data;if(task.canceled||task.stopping)throw new Error('上传已停止');const controller=new AbortController();task.controllers.add(controller)
    try{const start=(partNumber-1)*PART_SIZE,end=Math.min(task.file.size,start+PART_SIZE);const response=await fetch(signed.url,{method:'PUT',body:task.file.slice(start,end),signal:controller.signal});if(!response.ok)throw new Error(`分片 ${partNumber} 上传失败`);const etag=response.headers.get('etag');if(!etag)throw new Error('存储服务未返回 ETag');task.observations.push({attemptId:signed.attemptId,partNumber,outcome:'SUCCEEDED'});return{partNumber,etag}}
    catch(error){last=error;task.observations.push({attemptId:signed.attemptId,partNumber,outcome:'FAILED'});if(task.canceled||task.stopping)throw error;if(task.paused){await waitIfPaused(task);attempt--}else if(attempt<MAX_ATTEMPTS){task.message=`分片 ${partNumber} 重试 ${attempt}/${MAX_ATTEMPTS}`}}
    finally{task.controllers.delete(controller)}
  }throw last instanceof Error?last:new Error(`分片 ${partNumber} 上传失败`)
}
function canRetryConfirmation(task:Task){return task.confirmationUncertain&&!task.confirmingRequest&&!terminal(task)&&(!task.progressFile?.uploadProgress||task.progressFile.uploadProgress.phase==='UPLOADING')}
async function confirmCompletion(task:Task){
  if(disposed||task.confirmingRequest||!task.completionPayload)return
  task.confirmingRequest=true;task.status='confirming';task.pollError=false;updateMessage(task)
  try{
    const result=(await completeUpload(task.uploadId!,task.completionPayload,`${task.key}-complete`)).data
    if(disposed)return
    task.confirmationUncertain=false;task.fileId=result.id;observeResult(task,result)
  }catch{if(disposed)return;task.confirmationUncertain=true;task.status='verifying';task.pollError=true;updateMessage(task)}
  finally{task.confirmingRequest=false}
  if(!disposed&&!terminal(task))void poll(task)
}
async function retryConfirmation(task:Task){if(!canRetryConfirmation(task))return;clearTimeout(task.pollTimer);task.pollTimer=undefined;task.pollController?.abort();await confirmCompletion(task)}
function updateMessage(task:Task){
  if(!task.completionStarted||terminal(task))return
  const elapsed=Math.max(0,Math.floor((Date.now()-(task.verificationStartedAt??Date.now()))/1000))
  task.message=task.status!=='confirming'&&task.progressFile?.uploadProgress?uploadProgressText(task.progressFile,elapsed):`上传已完成 · ${task.status==='confirming'?'正在确认对象':'校验中'} · 已等待 ${elapsed} 秒${elapsed>=60?'；校验耗时较长，可稍后刷新文件列表；若持续未完成，请联系管理员检查校验任务':''}`
  if(canRetryConfirmation(task))task.message='上传已完成 · 确认结果未知，可点击“重试确认”安全重试；已等待 '+elapsed+' 秒'
  if(task.pollError)task.message+='；状态暂时无法获取，正在自动重试，可刷新文件列表查看'
}
function startClock(task:Task){if(!task.clockTimer)task.clockTimer=setInterval(()=>updateMessage(task),1000)}
function stopObservation(task:Task){clearTimeout(task.pollTimer);clearInterval(task.clockTimer);task.pollTimer=undefined;task.clockTimer=undefined;task.pollController?.abort();task.pollController=undefined}
function observeResult(task:Task,file:AwsFileObject){
  if(disposed)return
  task.progressFile=file;task.pollError=false
  if(file.status==='AVAILABLE'){stopObservation(task);task.status='done';task.percent=100;task.message='上传完成 · 校验通过';emit('completed',file)}
  else if(file.status==='FAILED'){stopObservation(task);task.status='failed';task.message=uploadProgressText(file);emit('completed',file);emit('failed',{fileName:task.relativePath||task.file.name,message:task.message})}
  else if(file.status==='UPLOADING'){task.status=file.uploadProgress?.phase==='CONFIRMING'?'confirming':'verifying';updateMessage(task)}
  else{stopObservation(task);task.status='done';task.message='文件状态已更新，请查看文件列表';emit('completed',file)}
}
async function poll(task:Task){
  if(disposed||terminal(task))return
  const controller=new AbortController();task.pollController=controller
  try{const file=(await getFile(task.fileId!,controller.signal,true)).data;if(disposed||controller.signal.aborted)return;observeResult(task,file)}
  catch{if(disposed||controller.signal.aborted)return;task.pollError=true;updateMessage(task)}
  finally{if(task.pollController===controller)task.pollController=undefined}
  if(!disposed&&!terminal(task))task.pollTimer=setTimeout(()=>{task.pollTimer=undefined;void poll(task)},task.pollError?5000:2000)
}
function waitIfPaused(task:Task){if(!task.paused)return Promise.resolve();return new Promise<void>(resolve=>task.resumeWaiters.push(resolve))}
function pause(task:Task){task.paused=true;task.status='paused';task.message='已暂停';task.controllers.forEach(x=>x.abort())}
function resume(task:Task){task.paused=false;task.status='uploading';task.message='上传中';task.resumeWaiters.splice(0).forEach(x=>x())}
async function abortSession(task:Task){if(!task.uploadId)return true;if(!task.abortPromise)task.abortPromise=abortUpload(task.uploadId,task.observations.splice(0),`${task.key}-abort`).then(()=>true).catch(()=>false);return task.abortPromise}
function finalizeCancel(task:Task){if(!task.cancelPromise)task.cancelPromise=(async()=>{const cleaned=await abortSession(task);if(cleaned){task.status='canceled';task.message='已取消'}else{task.status='failed';task.message='取消失败，存储会话清理未确认';emit('failed',{fileName:task.file.name,message:task.message})}})();return task.cancelPromise}
async function finishFailure(task:Task,error:unknown,abort:boolean){const base=error instanceof Error?error.message:'上传未能完成';const cleaned=abort?await abortSession(task):true;task.status='failed';task.message=cleaned?base:`${base}；存储会话清理未确认`;emit('failed',{fileName:task.relativePath||task.file.name,message:task.message})}
const terminal=(task:Task)=>['done','failed','canceled'].includes(task.status)
function stopTask(task:Task){if(task.completionStarted||terminal(task)||task.status==='canceling')return;task.canceled=true;task.stopping=true;task.paused=false;task.status='canceling';task.message='正在取消';task.controllers.forEach(x=>x.abort());task.resumeWaiters.splice(0).forEach(x=>x());if(task.fileId)void finalizeCancel(task)}
async function cancel(task:Task){if(task.completionStarted)return;const queued=task.status==='queued';stopTask(task);if(queued||task.fileId)await finalizeCancel(task)}
onBeforeUnmount(()=>{disposed=true;directoryController?.abort();tasks.value.forEach(task=>{stopObservation(task);if(!task.completionStarted&&!terminal(task))stopTask(task)})})
defineExpose({choose,retry,retryConfirmation,pause,resume,cancel,tasks})
</script>
<style scoped>
.uploader{padding:12px}.upload-icon{font-size:32px;color:#2563eb}.uploader small{display:block;color:#94a3b8;margin-top:6px}.upload-row{position:relative;padding:12px 0;border-bottom:1px solid #e5eaf1}.upload-meta{display:flex;justify-content:space-between;gap:12px;margin-bottom:6px}.upload-meta strong{overflow:hidden;text-overflow:ellipsis}.upload-meta span{color:#64748b;font-size:12px}.upload-actions{display:flex;justify-content:flex-end}
.directory-upload{margin:12px 0}.directory-upload .directory-error{color:#b91c1c}
</style>
