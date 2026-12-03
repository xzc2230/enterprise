/* @vitest-environment jsdom */
import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import { beforeEach, expect, it, vi } from 'vitest'
import AwsUpload from './index.vue'
import { uploadPackage, getUploadStatus } from '@/api/version/upload'

vi.mock('@/api/version/upload',()=>({uploadPackage:vi.fn(),uploadHot:vi.fn(),getUploadStatus:vi.fn()}))
const available={fileId:88,projectId:2,status:'AVAILABLE' as const,url:'/api/aws/files/88/download?token=test',objectKey:'key',size:3,md5:'hash',sha256:'a'.repeat(64)}
beforeEach(()=>vi.resetAllMocks())
function mount(){const host=document.createElement('div');document.body.append(host);const uploaded=vi.fn(),changed=vi.fn();const app=createApp(AwsUpload,{context:{projectId:2,folderId:5},onUploaded:uploaded,'onUpdate:modelValue':changed}).use(ElementPlus);const vm=app.mount(host) as unknown as {handleUpload(options:{file:File}):Promise<void>};return{vm,uploaded,changed,unmount(){app.unmount();host.remove()}}}
it('waits for legacy background verification before emitting a downloadable URL',async()=>{
  vi.mocked(uploadPackage).mockResolvedValue({code:200,msg:'ok',data:{...available,status:'UPLOADING',url:null}})
  vi.mocked(getUploadStatus).mockResolvedValue({code:200,msg:'ok',data:available})
  const h=mount();await h.vm.handleUpload({file:new File(['zip'],'file.zip')})
  expect(uploadPackage).toHaveBeenCalledWith(expect.any(File),{projectId:2,folderId:5},expect.any(String),expect.any(AbortSignal))
  expect(getUploadStatus).toHaveBeenCalledWith(88,expect.any(AbortSignal))
  expect(h.changed).toHaveBeenCalledWith(available.url)
  expect(h.uploaded).toHaveBeenCalledWith(expect.objectContaining({fileId:88,url:available.url}))
  h.unmount()
})
it('does not emit a success URL when verification fails',async()=>{
  vi.mocked(uploadPackage).mockResolvedValue({code:200,msg:'ok',data:{...available,status:'UPLOADING',url:null}})
  vi.mocked(getUploadStatus).mockResolvedValue({code:200,msg:'ok',data:{...available,status:'FAILED',url:null}})
  const h=mount();await h.vm.handleUpload({file:new File(['zip'],'file.zip')});expect(h.changed).not.toHaveBeenCalled();expect(h.uploaded).not.toHaveBeenCalled();h.unmount()
})
it('cancels status reads and prevents stale emits when unmounted',async()=>{
  vi.mocked(uploadPackage).mockResolvedValue({code:200,msg:'ok',data:{...available,status:'UPLOADING',url:null}})
  vi.mocked(getUploadStatus).mockImplementationOnce((_id,signal)=>new Promise((_resolve,reject)=>signal?.addEventListener('abort',()=>reject(new Error('cancelled')),{once:true})))
  const h=mount(),pending=h.vm.handleUpload({file:new File(['zip'],'file.zip')});await new Promise(resolve=>setTimeout(resolve,0))
  const signal=vi.mocked(getUploadStatus).mock.calls[0][1]!;h.unmount();expect(signal.aborted).toBe(true);await pending;expect(h.changed).not.toHaveBeenCalled()
})
