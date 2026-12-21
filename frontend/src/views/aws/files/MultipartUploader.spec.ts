/* @vitest-environment jsdom */
import { createApp, type ComponentPublicInstance } from 'vue'
import ElementPlus from 'element-plus'
import * as Icons from '@element-plus/icons-vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import MultipartUploader from './components/MultipartUploader.vue'
import { abortUpload, completeUpload, initiateUpload, signUploadPart } from '@/api/aws/upload'
import { createFolder, listFolders } from '@/api/aws/folder'

import { getFile } from '@/api/aws/file'
vi.mock('@/api/aws/file',()=>({getFile:vi.fn()}))
vi.mock('@/api/aws/upload',()=>({initiateUpload:vi.fn(),signUploadPart:vi.fn(),completeUpload:vi.fn(),abortUpload:vi.fn()}))
vi.mock('@/api/aws/folder',()=>({createFolder:vi.fn(),listFolders:vi.fn()}))
vi.mock('hash-wasm',()=>({createSHA256:vi.fn(async()=>({init:vi.fn(),update:vi.fn(),digest:vi.fn(()=> '0'.repeat(64))}))}))
const flush=()=>new Promise(resolve=>setTimeout(resolve,0))
// jsdom's Blob intentionally omits arrayBuffer(); real supported browsers provide it.
// Exercise the production chunked hashing path through FileReader instead of allowing
// every upload test to terminate before initiateUpload.
if (!Blob.prototype.arrayBuffer) Blob.prototype.arrayBuffer=function(){return new Promise<ArrayBuffer>((resolve,reject)=>{const reader=new FileReader();reader.onerror=()=>reject(reader.error);reader.onload=()=>resolve(reader.result as ArrayBuffer);reader.readAsArrayBuffer(this)})}
function mount(props:Record<string,unknown>={}){const host=document.createElement('div');document.body.append(host);const app=createApp(MultipartUploader,{projectId:1,folderId:2,...props}).use(ElementPlus);Object.entries(Icons).forEach(([name,icon])=>app.component(name,icon));const vm=app.mount(host) as ComponentPublicInstance&Record<string,any>;return{vm,host,unmount:()=>{app.unmount();host.remove()}}}
function uploadFile(size=17*1024*1024){return new File([new Uint8Array(size)],'bundle.zip',{type:'application/zip'})}
function directoryFile(path:string){
  const file=new File(['data'],path.split('/').at(-1)!,{type:'application/zip'})
  return Object.defineProperty(file,'webkitRelativePath',{value:path})
}
function selectLocalDirectory(host:HTMLElement,files:File[]){
  const input=host.querySelector<HTMLInputElement>('input[webkitdirectory]')
  expect(input).toBeTruthy()
  Object.defineProperty(input!,'files',{value:files})
  input!.dispatchEvent(new Event('change',{bubbles:true}))
}

describe('multipart uploader',()=>{
  it('links a retry to its failed record',async()=>{const target={id:19,projectId:7,folderId:9,displayName:'photo.png',contentType:'image/png',sizeBytes:10,status:'FAILED'};vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('',{status:200,headers:{etag:'ok'}})));const h=mount({target,retrySourceId:19});h.vm.choose({raw:new File([new Uint8Array(10)],'photo.png',{type:'image/png'})});while(!vi.mocked(initiateUpload).mock.calls.length)await flush();expect(initiateUpload).toHaveBeenCalledWith(expect.objectContaining({retryFileId:19}),expect.any(String));h.unmount()})
  it('retries a failed file with a fresh idempotency key',async()=>{vi.mocked(initiateUpload).mockRejectedValueOnce(new Error('failed'));vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('',{status:200,headers:{etag:'ok'}})));const h=mount();h.vm.choose({raw:uploadFile(1024)});while(h.vm.tasks[0]?.status!=='failed')await flush();h.vm.retry(h.vm.tasks[0]);while(vi.mocked(initiateUpload).mock.calls.length<2)await flush();expect(vi.mocked(initiateUpload).mock.calls[1][1]).not.toBe(vi.mocked(initiateUpload).mock.calls[0][1]);h.unmount()})
  it('sends the replacement target and its original directory',async()=>{const target={id:19,projectId:7,folderId:9,displayName:'photo.png',contentType:'image/png',sizeBytes:10,status:'AVAILABLE'};vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('',{status:200,headers:{etag:'ok'}})));const h=mount({target,replace:true});h.vm.choose({raw:new File([new Uint8Array(10)],'new.png',{type:'image/png'})});while(!vi.mocked(initiateUpload).mock.calls.length)await flush();expect(initiateUpload).toHaveBeenCalledWith(expect.objectContaining({projectId:7,folderId:9,displayName:'photo.png',replaceFileId:19}),expect.any(String));h.unmount()})
  it('uses the upload session ID rather than file ID to sign parts',async()=>{vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('',{status:200,headers:{etag:'ok'}})));const h=mount();h.vm.choose({raw:uploadFile(1024)});while(!vi.mocked(completeUpload).mock.calls.length)await flush();expect(signUploadPart).toHaveBeenCalledWith('s3-upload',1,expect.any(Array));h.unmount()})
  afterEach(()=>{vi.useRealTimers();vi.unstubAllGlobals()})
  beforeEach(()=>{vi.clearAllMocks();Object.defineProperty(globalThis,'crypto',{configurable:true,value:{randomUUID:()=>`00000000-0000-4000-8000-${String(Math.random()).slice(2,14).padEnd(12,'0')}`}});vi.mocked(initiateUpload).mockResolvedValue({data:{fileId:44,uploadId:'s3-upload',partSizeBytes:16*1024*1024}});vi.mocked(signUploadPart).mockImplementation(async(_id,part)=>({data:{partNumber:part,url:`https://upload/${part}`,expiresAt:new Date(Date.now()+60000).toISOString(),attemptId:`00000000-0000-4000-8000-${String(part).padStart(12,'0')}`}}));vi.mocked(completeUpload).mockResolvedValue({data:{id:44,projectId:1,folderId:2,displayName:'bundle.zip',contentType:'application/zip',sizeBytes:1,status:'AVAILABLE'}});vi.mocked(abortUpload).mockResolvedValue(undefined)})
  it('uploads a folder through its actual nested destination IDs and reuses an existing folder',async()=>{
    vi.mocked(listFolders).mockImplementation(async(_project,parent)=>({data:parent===2
      ? [{id:10,projectId:1,parentId:2,folderName:'发布目录',depth:1,status:'ACTIVE'}] : []}))
    vi.mocked(createFolder).mockResolvedValue({data:{id:11,projectId:1,parentId:10,folderName:'资源',depth:2,status:'ACTIVE'}})
    vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('',{headers:{etag:'ok'}})))
    const h=mount()
    try {
      selectLocalDirectory(h.host,[directoryFile('发布目录/资源/文件.zip'),directoryFile('发布目录/入口.zip')])
      await vi.waitFor(()=>expect(completeUpload).toHaveBeenCalledTimes(2))
      expect(createFolder).toHaveBeenCalledTimes(1)
      expect(vi.mocked(createFolder).mock.calls[0][0]).toEqual({projectId:1,parentId:10,folderName:'资源'})
      expect(initiateUpload).toHaveBeenCalledWith(expect.objectContaining({folderId:10,displayName:'入口.zip'}),expect.any(String))
      expect(initiateUpload).toHaveBeenCalledWith(expect.objectContaining({folderId:11,displayName:'文件.zip'}),expect.any(String))
      expect(h.host.textContent).toContain('发布目录/资源/文件.zip')
    } finally { h.unmount() }
  })

  it('creates an empty child from a browser directory handle',async()=>{
    const empty={kind:'directory',name:'空目录',async *values(){}}
    const root={kind:'directory',name:'目录上传',async *values(){yield empty}}
    vi.stubGlobal('showDirectoryPicker',vi.fn().mockResolvedValue(root))
    vi.mocked(listFolders).mockResolvedValue({data:[]})
    vi.mocked(createFolder).mockImplementation(async data=>({data:{
      id:data.parentId===2?10:11,projectId:1,parentId:data.parentId,folderName:data.folderName,
      depth:data.parentId===2?1:2,status:'ACTIVE'
    }}))
    const refreshed=vi.fn()
    const h=mount({onDirectoriesChanged:refreshed})
    try {
      const button=[...h.host.querySelectorAll('button')].find(item=>item.textContent?.trim()==='选择文件夹')
      expect(button).toBeTruthy()
      button!.click()
      await vi.waitFor(()=>expect(refreshed).toHaveBeenCalledTimes(1))
      expect(vi.mocked(createFolder).mock.calls.map(([data])=>[data.parentId,data.folderName])).toEqual([[2,'目录上传'],[10,'空目录']])
      expect(initiateUpload).not.toHaveBeenCalled()
    } finally { h.unmount() }
  })

  it('keeps a directory batch bounded and allows canceling a queued file',async()=>{
    vi.mocked(listFolders).mockResolvedValue({data:[{id:10,projectId:1,parentId:2,folderName:'目录',depth:1,status:'ACTIVE'}]})
    const releases:(()=>void)[]=[]
    let active=0,max=0
    vi.stubGlobal('fetch',vi.fn(async()=>{
      active++;max=Math.max(max,active)
      await new Promise<void>(resolve=>releases.push(resolve))
      active--
      return new Response('',{headers:{etag:'ok'}})
    }))
    const h=mount()
    try {
      selectLocalDirectory(h.host,['一','二','三','四','五','六'].map(name=>directoryFile(`目录/${name}.zip`)))
      await vi.waitFor(()=>expect(releases).toHaveLength(4))
      expect(initiateUpload).toHaveBeenCalledTimes(4)
      const queued=h.vm.tasks.find((task:{displayName:string})=>task.displayName==='五.zip')
      await h.vm.cancel(queued)
      expect(queued.status).toBe('canceled')
      releases.splice(0).forEach(release=>release())
      await vi.waitFor(()=>expect(releases).toHaveLength(1))
      releases.splice(0).forEach(release=>release())
      await vi.waitFor(()=>expect(completeUpload).toHaveBeenCalledTimes(5))
      expect(initiateUpload).not.toHaveBeenCalledWith(expect.objectContaining({displayName:'五.zip'}),expect.any(String))
      expect(max).toBe(4)
    } finally {
      releases.splice(0).forEach(release=>release())
      h.unmount()
    }
  })
  it('directly PUTs a new directory file and skips a verified duplicate',async()=>{
    vi.mocked(listFolders).mockResolvedValue({data:[{id:10,projectId:1,parentId:2,folderName:'目录',depth:1,status:'ACTIVE'}]})
    const headers={'if-none-match':'*','x-amz-checksum-sha256':'encoded'}
    vi.mocked(initiateUpload).mockImplementation(async data=>({data:data.displayName==='新.zip'
      ?{fileId:44,mode:'PUT',uploadId:'direct',partSizeBytes:0,put:{url:'https://upload/new',headers}}
      :{fileId:31,mode:'SKIPPED',partSizeBytes:0}}))
    const send=vi.fn().mockResolvedValue(new Response(null,{status:200}))
    vi.stubGlobal('fetch',send)
    const h=mount()
    try {
      selectLocalDirectory(h.host,[directoryFile('目录/新.zip'),directoryFile('目录/旧.zip')])
      await vi.waitFor(()=>expect(h.vm.tasks.filter((task:{status:string})=>task.status==='done')).toHaveLength(2))
      expect(initiateUpload).toHaveBeenCalledWith(expect.objectContaining({directoryUpload:true,displayName:'新.zip'}),expect.any(String))
      expect(send).toHaveBeenCalledOnce()
      expect(send).toHaveBeenCalledWith('https://upload/new',expect.objectContaining({method:'PUT',headers}))
      expect(signUploadPart).not.toHaveBeenCalled()
      expect(completeUpload).toHaveBeenCalledOnce()
      expect(completeUpload).toHaveBeenCalledWith('direct',expect.objectContaining({parts:[],results:[]}),expect.any(String))
      expect(h.host.textContent).toContain('已跳过')
    } finally { h.unmount() }
  })
  it('uses 16 MiB parts, never exceeds three workers and completes with ordered etags',async()=>{let active=0,max=0;vi.stubGlobal('fetch',vi.fn(async()=>{active++;max=Math.max(max,active);await flush();active--;return new Response('',{status:200,headers:{etag:'"etag"'}})}));const h=mount();h.vm.choose({raw:uploadFile(49*1024*1024)});while(!vi.mocked(completeUpload).mock.calls.length)await flush();expect(signUploadPart).toHaveBeenCalledTimes(4);expect(max).toBeLessThanOrEqual(3);expect(completeUpload).toHaveBeenCalledWith('s3-upload',expect.objectContaining({parts:[{partNumber:1,etag:'"etag"'},{partNumber:2,etag:'"etag"'},{partNumber:3,etag:'"etag"'},{partNumber:4,etag:'"etag"'}]}),expect.any(String));h.unmount()})
  it('refreshes a failed or expired part URL and stops after at most three attempts',async()=>{vi.stubGlobal('fetch',vi.fn().mockResolvedValueOnce(new Response('',{status:403})).mockResolvedValue(new Response('',{status:200,headers:{etag:'ok'}})));const h=mount();h.vm.choose({raw:uploadFile(1024)});while(!vi.mocked(completeUpload).mock.calls.length)await flush();expect(signUploadPart).toHaveBeenCalledTimes(2);expect(vi.mocked(signUploadPart).mock.calls[1][2]).toEqual([expect.objectContaining({outcome:'FAILED'})]);h.unmount()})
  it('pauses, resumes, reports progress and aborts a canceled upload',async()=>{let release!:()=>void;vi.stubGlobal('fetch',vi.fn(()=>new Promise<Response>(resolve=>{release=()=>resolve(new Response('',{status:200,headers:{etag:'ok'}}))})));const h=mount();h.vm.choose({raw:uploadFile(1024)});while(!h.vm.tasks[0]?.fileId)await flush();const task=h.vm.tasks[0];h.vm.pause(task);expect(task.status).toBe('paused');h.vm.resume(task);expect(task.status).toBe('uploading');release();await flush();const second=uploadFile(1024);h.vm.choose({raw:second});while(!h.vm.tasks[0]?.fileId)await flush();await h.vm.cancel(h.vm.tasks[0]);expect(abortUpload).toHaveBeenCalled();h.unmount()})
  it('aborts a session when cancel wins the initiate race',async()=>{let finish!:(value:any)=>void;vi.mocked(initiateUpload).mockReturnValueOnce(new Promise(resolve=>{finish=resolve}));const h=mount();h.vm.choose({raw:uploadFile(1024)});while(!vi.mocked(initiateUpload).mock.calls.length)await flush();const task=h.vm.tasks[0];await h.vm.cancel(task);finish({data:{fileId:91,uploadId:'late',partSizeBytes:16*1024*1024}});while(!vi.mocked(abortUpload).mock.calls.length)await flush();expect(abortUpload).toHaveBeenCalledWith('late',expect.any(Array),expect.any(String));h.unmount()})
  it('waits for workers and aborts after terminal part failure',async()=>{vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('',{status:500})));const h=mount();h.vm.choose({raw:uploadFile(17*1024*1024)});while(!vi.mocked(abortUpload).mock.calls.length)await flush();expect(completeUpload).not.toHaveBeenCalled();expect(h.vm.tasks[0].status).toBe('failed');h.unmount()})
  it('does not report canceled when provider abort fails',async()=>{vi.mocked(abortUpload).mockRejectedValueOnce(new Error('offline'));vi.stubGlobal('fetch',vi.fn(()=>new Promise<Response>(()=>{})));const h=mount();h.vm.choose({raw:uploadFile(1024)});while(!h.vm.tasks[0]?.fileId)await flush();await h.vm.cancel(h.vm.tasks[0]);expect(h.vm.tasks[0].status).toBe('failed');expect(h.vm.tasks[0].message).toContain('清理未确认');h.unmount()})
  it('stops hashing when the component is unmounted',async()=>{const h=mount();h.vm.choose({raw:uploadFile(1024)});h.unmount();await flush();expect(initiateUpload).not.toHaveBeenCalled()})
  it('aborts a late session when unmounted during initiate',async()=>{let finish!:(value:any)=>void;vi.mocked(initiateUpload).mockReturnValueOnce(new Promise(resolve=>{finish=resolve}));const h=mount();h.vm.choose({raw:uploadFile(1024)});while(!vi.mocked(initiateUpload).mock.calls.length)await flush();h.unmount();finish({data:{fileId:92,uploadId:'late-unmount',partSizeBytes:16*1024*1024}});while(!vi.mocked(abortUpload).mock.calls.length)await flush();expect(abortUpload).toHaveBeenCalledWith('late-unmount',expect.any(Array),expect.any(String))})
  it('aborts fetch, releases a pause waiter and cleans the provider session on unmount',async()=>{let signal!:AbortSignal;vi.stubGlobal('fetch',vi.fn((_url,init)=>{signal=(init as RequestInit).signal as AbortSignal;return new Promise<Response>((_resolve,reject)=>signal.addEventListener('abort',()=>reject(new DOMException('aborted','AbortError'))))}));const h=mount();h.vm.choose({raw:uploadFile(1024)});while(!signal)await flush();const task=h.vm.tasks[0];h.vm.pause(task);await flush();h.unmount();await flush();expect(signal.aborted).toBe(true);expect(task.resumeWaiters).toHaveLength(0);expect(abortUpload).toHaveBeenCalledWith('s3-upload',expect.any(Array),expect.any(String))})
  it('keeps committed uploads verifying and follows the final file ID until available',async()=>{
    vi.mocked(completeUpload).mockResolvedValueOnce({data:{id:77,status:'UPLOADING'} as any})
    let finish!:(value:any)=>void
    vi.mocked(getFile).mockReturnValueOnce(new Promise(resolve=>{finish=resolve}))
    vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('',{headers:{etag:'ok'}})))
    const completed=vi.fn(),h=mount({onCompleted:completed});h.vm.choose({raw:uploadFile(10)})
    await vi.waitFor(()=>expect(h.vm.tasks[0]?.status).toBe('verifying'))
    expect(getFile).toHaveBeenCalledWith(77,expect.any(AbortSignal),true);expect(completed).not.toHaveBeenCalled()
    expect(h.vm.tasks[0].message).toContain('上传已完成')
    finish({data:{id:77,status:'AVAILABLE'}});await vi.waitFor(()=>expect(h.vm.tasks[0].status).toBe('done'))
    expect(completed).toHaveBeenCalledWith(expect.objectContaining({id:77,status:'AVAILABLE'}));h.unmount()
  })
  it('recovers from progress read errors without reporting upload failure and clears polling on unmount',async()=>{
    vi.mocked(completeUpload).mockResolvedValueOnce({data:{id:44,status:'UPLOADING'} as any})
    let reject!:(error:Error)=>void
    vi.mocked(getFile).mockReturnValueOnce(new Promise((_resolve,no)=>{reject=no})).mockResolvedValue({data:{id:44,status:'UPLOADING'} as any})
    vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('',{headers:{etag:'ok'}})))
    const failed=vi.fn(),h=mount({onFailed:failed});h.vm.choose({raw:uploadFile(10)})
    await vi.waitFor(()=>expect(getFile).toHaveBeenCalledTimes(1));vi.useFakeTimers();reject(new Error('offline'));await vi.advanceTimersByTimeAsync(0)
    expect(h.vm.tasks[0].status).toBe('verifying');expect(failed).not.toHaveBeenCalled();expect(h.vm.tasks[0].message).toContain('自动重试')
    await vi.advanceTimersByTimeAsync(5100);expect(getFile).toHaveBeenCalledTimes(2);expect(h.vm.tasks[0].message).not.toContain('自动重试')
    h.unmount();const calls=vi.mocked(getFile).mock.calls.length
    await vi.advanceTimersByTimeAsync(10000);expect(getFile).toHaveBeenCalledTimes(calls);expect(abortUpload).not.toHaveBeenCalled()
  })
  it('aborts in-flight progress reads and ignores late terminal responses after unmount',async()=>{
    vi.mocked(completeUpload).mockResolvedValueOnce({data:{id:44,status:'UPLOADING'} as any})
    let finish!:(value:any)=>void;vi.mocked(getFile).mockReturnValueOnce(new Promise(resolve=>{finish=resolve}))
    vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('',{headers:{etag:'ok'}})))
    const completed=vi.fn(),h=mount({onCompleted:completed});h.vm.choose({raw:uploadFile(10)})
    await vi.waitFor(()=>expect(getFile).toHaveBeenCalledTimes(1));const signal=vi.mocked(getFile).mock.calls[0][1]!
    h.unmount();expect(signal.aborted).toBe(true);finish({data:{id:44,status:'AVAILABLE'}});await flush()
    expect(completed).not.toHaveBeenCalled();expect(abortUpload).not.toHaveBeenCalled()
  })
  it('does not abort while completion is in flight and resumes observation after a completion timeout',async()=>{
    let reject!:(error:Error)=>void;vi.mocked(completeUpload).mockReturnValueOnce(new Promise((_resolve,no)=>{reject=no}))
    vi.mocked(getFile).mockResolvedValue({data:{id:44,status:'AVAILABLE'} as any})
    vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('',{headers:{etag:'ok'}})))
    const h=mount();h.vm.choose({raw:uploadFile(10)});await vi.waitFor(()=>expect(completeUpload).toHaveBeenCalledTimes(1))
    expect(h.vm.tasks[0].status).toBe('confirming');await h.vm.cancel(h.vm.tasks[0]);expect(abortUpload).not.toHaveBeenCalled()
    reject(new Error('timeout'));await vi.waitFor(()=>expect(h.vm.tasks[0].status).toBe('done'));h.unmount()
  })

  it('reports a terminal verification failure and stops its timers without aborting the object',async()=>{
    vi.mocked(completeUpload).mockResolvedValueOnce({data:{id:44,status:'UPLOADING'} as any})
    let finish!:(value:any)=>void;vi.mocked(getFile).mockReturnValueOnce(new Promise(resolve=>{finish=resolve}))
    vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('',{headers:{etag:'ok'}})))
    const failed=vi.fn(),completed=vi.fn(),h=mount({onFailed:failed,onCompleted:completed});h.vm.choose({raw:uploadFile(10)})
    await vi.waitFor(()=>expect(getFile).toHaveBeenCalledTimes(1));vi.useFakeTimers();finish({data:{id:44,status:'FAILED',failureKind:'UPLOAD'}})
    await vi.advanceTimersByTimeAsync(0);expect(h.vm.tasks[0].status).toBe('failed');expect(failed).toHaveBeenCalledTimes(1);expect(completed).toHaveBeenCalledWith(expect.objectContaining({status:'FAILED'}))
    await vi.advanceTimersByTimeAsync(10000);expect(getFile).toHaveBeenCalledTimes(1);expect(abortUpload).not.toHaveBeenCalled();h.unmount()
  })

  it('retries a lost completion request using its exact body and idempotency key',async()=>{
    vi.mocked(completeUpload).mockRejectedValueOnce(new Error('timeout')).mockResolvedValueOnce({data:{id:44,status:'AVAILABLE'} as any})
    vi.mocked(getFile).mockResolvedValue({data:{id:44,status:'UPLOADING',uploadProgress:{phase:'UPLOADING'}} as any})
    vi.stubGlobal('fetch',vi.fn().mockResolvedValue(new Response('',{headers:{etag:'ok'}})))
    const h=mount();h.vm.choose({raw:uploadFile(10)});await vi.waitFor(()=>expect(getFile).toHaveBeenCalledTimes(1))
    expect(h.vm.tasks[0].message).toContain('重试确认');const original=vi.mocked(completeUpload).mock.calls[0]
    await h.vm.retryConfirmation(h.vm.tasks[0]);expect(vi.mocked(completeUpload).mock.calls[1]).toEqual(original)
    expect(h.vm.tasks[0].status).toBe('done');expect(initiateUpload).toHaveBeenCalledTimes(1);expect(abortUpload).not.toHaveBeenCalled();h.unmount()
  })

})
