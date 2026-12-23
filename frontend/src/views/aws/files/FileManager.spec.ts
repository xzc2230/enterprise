/* @vitest-environment jsdom */
import { createApp, nextTick, type ComponentPublicInstance } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus'
import * as Icons from '@element-plus/icons-vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import FileManager from './index.vue'
import Pagination from '@/components/Pagination/index.vue'
import { useAuthStore } from '@/stores/auth'
import { setupDirectives } from '@/directives/permission'
import { listProjects } from '@/api/aws/project'
import { getFolderStoragePath, listFolders } from '@/api/aws/folder'
import { getFile, listDownloadLocations, listFiles, listRecycleBin, recycleFile, dismissFailedFile } from '@/api/aws/file'
import { latestMonthlyBill } from '@/api/aws/billing'
import { abortUploadForFile } from '@/api/aws/upload'

vi.mock('@/api/aws/project',()=>({listProjects:vi.fn()}))
vi.mock('@/api/aws/folder',()=>({getFolderStoragePath:vi.fn(),listFolders:vi.fn(),createFolder:vi.fn(),renameFolder:vi.fn(),moveFolder:vi.fn(),recycleFolder:vi.fn(),restoreFolder:vi.fn()}))
vi.mock('@/api/aws/file',()=>({listFiles:vi.fn(),listDownloadLocations:vi.fn(),listRecycleBin:vi.fn(),getFile:vi.fn(),renameFile:vi.fn(),moveFile:vi.fn(),recycleFile:vi.fn(),restoreFile:vi.fn(),dismissFailedFile:vi.fn()}))
vi.mock('@/api/aws/billing',()=>({latestMonthlyBill:vi.fn()}))
vi.mock('@/api/aws/upload',()=>({abortUploadForFile:vi.fn(),initiateUpload:vi.fn(),signUploadPart:vi.fn(),completeUpload:vi.fn(),abortUpload:vi.fn()}))

const project={id:7,merchantNo:'M1',projectCode:'core',projectName:'核心项目',storageConfigId:2,currency:'USD',status:'ENABLED' as const,rootFolderId:70,storageBindingLocked:true}
const docs={id:71,projectId:7,parentId:70,folderName:'文档',depth:1,status:'ACTIVE' as const}
const file={id:9,projectId:7,folderId:71,displayName:'manual.pdf',contentType:'application/pdf',sizeBytes:1024,status:'AVAILABLE' as const}
const detail={...file,storageConfigId:2,region:'ap-southeast-1',bucket:'company-files',references:[],downloadUrl:'/api/aws/files/9/download'}
const flush=()=>new Promise(resolve=>setTimeout(resolve,0))

async function mount(permissions:string[]=['aws:file:list','aws:file:upload','aws:file:remove']){
  const pinia=createPinia();setActivePinia(pinia);const auth=useAuthStore();auth.accessToken='x';auth.expiresAt=Date.now()+60000;auth.profileHydrated=true;auth.permissions=permissions
  const router=createRouter({history:createMemoryHistory(),routes:[{path:'/',component:{template:'<div />'}},{path:'/aws/storage',component:{template:'<div />'}}]});await router.push('/')
  const host=document.createElement('div');document.body.append(host);const app=createApp(FileManager).use(pinia).use(router).use(ElementPlus).component('pagination',Pagination);Object.entries(Icons).forEach(([name,icon])=>app.component(name,icon));setupDirectives(app)
  const vm=app.mount(host) as ComponentPublicInstance & Record<string,any>;await flush();return{vm,host,unmount:()=>{app.unmount();host.remove()}}
}

describe('three-column file manager',()=>{
  beforeEach(()=>{
    vi.mocked(getFolderStoragePath).mockResolvedValue({data:'company-files/merchant/M1/project/core/objects/by-folder/'})
    vi.spyOn(ElMessage,'success').mockImplementation(()=>({close:vi.fn()}))
  })
  it('copies the complete bucket path for the selected directory',async()=>{
    const path='company-files/merchant/M1/project/core/objects/by-folder/文档/'
    const writeText=vi.fn().mockResolvedValue(undefined)
    const previousClipboard=Object.getOwnPropertyDescriptor(navigator,'clipboard')
    Object.defineProperty(navigator,'clipboard',{value:{writeText},configurable:true})
    vi.mocked(getFolderStoragePath).mockResolvedValue({data:path})
    const h=await mount()
    try {
      h.vm.openChild(docs)
      await flush()
      const button=[...h.host.querySelectorAll('button')].find(item=>item.textContent?.trim()==='复制目录')
      expect(button).toBeDefined()
      button!.click()
      await flush()
      expect(getFolderStoragePath).toHaveBeenLastCalledWith(7,71,expect.any(AbortSignal))
      expect(writeText).toHaveBeenCalledWith(path)
    } finally {
      h.unmount()
      if(previousClipboard)Object.defineProperty(navigator,'clipboard',previousClipboard)
      else Reflect.deleteProperty(navigator,'clipboard')
    }
  })

  it('downloads all directory and file paths, including nested folders and later file pages',async()=>{
    const root='company-files/merchant/M1/project/core/objects/by-folder/文档/'
    const nested={...docs,id:72,parentId:71,depth:2,folderName:'100%'}
    const empty={...docs,id:73,parentId:72,depth:3,folderName:'空目录'}
    const paths=new Map([[71,root],[72,root+'100%25/'],[73,root+'100%25/空目录/']])
    vi.mocked(getFolderStoragePath).mockImplementation(async(_project,id)=>({data:paths.get(id)||root}))
    vi.mocked(listFolders).mockImplementation(async(_project,id)=>({data:id===71?[nested]:id===72?[empty]:[]}))
    const snapshot='merchant/M1/project/core/.file-center/published/hash/generation/content'
    const retainedKey='merchant/M1/project/core/objects/by-folder/旧目录/原文件名.txt'
    vi.mocked(listFiles).mockResolvedValue({data:{items:[file],total:1}})
    vi.mocked(listDownloadLocations).mockImplementation(async({folderId,afterId})=>({data:folderId===71
      ? afterId===0
        ? {items:[{displayName:file.displayName,bucket:'company-files',key:snapshot,versionId:'snapshot-version'}],nextAfterId:9}
        : {items:[{displayName:'第二页.txt',bucket:'company-files',key:retainedKey,versionId:'null'}]}
      : {items:folderId===72?[{displayName:'说明.txt',bucket:'company-files',key:'nested/read-key'}]:[]}}))
    const createUrl=vi.fn((_blob:Blob)=>'blob:directory-list')
    const revokeUrl=vi.fn()
    vi.stubGlobal('URL',Object.assign(class extends URL {},{createObjectURL:createUrl,revokeObjectURL:revokeUrl}))
    const click=vi.spyOn(HTMLAnchorElement.prototype,'click').mockImplementation(function(this:HTMLAnchorElement){
      expect(this.download).toBe('文档-目录清单.txt')
    })
    const h=await mount(['aws:file:list','aws:file:download'])
    try {
      h.vm.openChild(docs)
      await flush()
      const button=[...h.host.querySelectorAll('button')].find(item=>item.textContent?.trim()==='下载目录清单')
      expect(button).toBeDefined()
      button!.click()
      await vi.waitFor(()=>expect(click).toHaveBeenCalledOnce())
      expect(createUrl).toHaveBeenCalledOnce()
      const content=await new Promise<string>((resolve,reject)=>{
        const reader=new FileReader()
        reader.onload=()=>resolve(String(reader.result))
        reader.onerror=()=>reject(reader.error)
        reader.readAsText(createUrl.mock.calls[0][0])
      })
      expect(content.split(/\r?\n/).filter(Boolean)).toEqual([
        '类型\t文件名\tS3 路径\t版本号',
        `目录\t\ts3://${root}\t`,
        `文件\tmanual.pdf\ts3://company-files/${snapshot}\tsnapshot-version`,
        `文件\t第二页.txt\ts3://company-files/${retainedKey}\tnull`,
        `目录\t\ts3://${paths.get(72)}\t`,
        '文件\t说明.txt\ts3://company-files/nested/read-key\t',
        `目录\t\ts3://${paths.get(73)}\t`,
      ])
      await vi.waitFor(()=>expect(revokeUrl).toHaveBeenCalledWith('blob:directory-list'))
    } finally {
      h.unmount()
      click.mockRestore()
      vi.unstubAllGlobals()
    }
  },20000)

  it('offers removal for failed records without recycling an unavailable object',async()=>{
    const failed={...file,status:'FAILED' as const,failureKind:'UPLOAD' as const};
    vi.mocked(listFiles).mockResolvedValue({data:{items:[failed],total:1}});
    vi.mocked(dismissFailedFile).mockResolvedValue(undefined as never);
    vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never);
    const h=await mount();await flush();const remove=[...h.host.querySelectorAll('button')].find(b=>b.textContent?.includes('移除记录'))!;
    expect(remove).toBeTruthy();remove.click();await flush();expect(dismissFailedFile).toHaveBeenCalledWith(9);expect(recycleFile).not.toHaveBeenCalled();h.unmount();
  })
  it('routes a failed image retry to a confirmed same-name image update',async()=>{
    const failed={...file,status:'FAILED' as const,failureKind:'UPLOAD' as const,contentType:'image/png'};
    const available={...file,id:10,contentType:'image/png'};
    vi.mocked(listFiles).mockResolvedValue({data:{items:[failed,available],total:2}});
    vi.mocked(getFile).mockResolvedValue({data:{...detail,...available,references:[]}});
    vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never);
    const h=await mount();await flush();await h.vm.openUpload(failed);
    expect(ElMessageBox.confirm).toHaveBeenCalled();expect(h.vm.uploadOpen).toBe(true);
    expect(h.vm.replaceUpload).toBe(true);expect(h.vm.uploadTarget.id).toBe(10);expect(h.vm.retrySourceId).toBe(9);h.unmount();
  })
  it('offers retry for failed uploads and update for available images',async()=>{vi.mocked(listFiles).mockResolvedValue({data:{items:[{...file,status:'FAILED',failureKind:'UPLOAD'},{...file,id:10,contentType:'image/png'}],total:2}});const h=await mount();await flush();expect(h.host.textContent).toContain('重新上传');expect(h.host.textContent).toContain('更新图片');h.unmount()})
  it('blocks image update when a release references it',async()=>{const h=await mount();vi.mocked(getFile).mockResolvedValueOnce({data:{...detail,references:[{releaseId:1,releaseNo:'R1',status:'DRAFT',fileRole:'RESOURCE'}]}});await h.vm.replaceImage({...file,contentType:'image/png'});expect(h.vm.uploadOpen).toBe(false);h.unmount()})
  beforeEach(()=>{vi.clearAllMocks();vi.mocked(listProjects).mockResolvedValue({data:{items:[project],total:1}});vi.mocked(listFolders).mockResolvedValue({data:[docs]});vi.mocked(listFiles).mockResolvedValue({data:{items:[file],total:1}});vi.mocked(listRecycleBin).mockResolvedValue({data:{items:[],total:0}});vi.mocked(getFile).mockResolvedValue({data:detail});vi.mocked(latestMonthlyBill).mockResolvedValue({data:{items:[],total:0,estimate:true,disclaimer:'估算'}})})
  it('lets the uploader stop an orphaned file session from the list',async()=>{vi.mocked(listFiles).mockResolvedValue({data:{items:[{...file,status:'UPLOADING'}],total:1}});vi.mocked(abortUploadForFile).mockResolvedValue(undefined as never);vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never);const h=await mount();await flush();expect(h.host.textContent).toContain('终止上传');await h.vm.abortSelectedUpload({...file,status:'UPLOADING'});expect(abortUploadForFile).toHaveBeenCalledWith(9,expect.any(String));h.unmount()})
  it('selects a project, lazily opens a folder, maintains breadcrumbs and loads file detail',async()=>{const h=await mount();expect(listFolders).toHaveBeenCalledWith(7,70,expect.any(AbortSignal));h.vm.openChild(docs);await flush();expect(listFiles).toHaveBeenLastCalledWith(expect.objectContaining({projectId:7,folderId:71}),expect.any(AbortSignal));expect(h.vm.crumbs.map((x:typeof docs)=>x.folderName)).toEqual(['文档']);await h.vm.selectFile(file);expect(getFile).toHaveBeenCalledWith(9,expect.any(AbortSignal));expect(h.vm.detail.bucket).toBe('company-files');h.unmount()})
  it('removes permission-controlled actions for a read-only operator',async()=>{const h=await mount(['aws:file:list']);expect(h.host.textContent).not.toContain('上传文件');expect(h.host.textContent).not.toContain('移入回收站');h.unmount()})
  it('asks for confirmation before permanent deletion and can enter the historical recycle bin',async()=>{vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never);const h=await mount();await h.vm.recycleSelected(file);expect(ElMessageBox.confirm).toHaveBeenCalled();expect(recycleFile).toHaveBeenCalledWith(9,expect.any(String),true);h.vm.openRecycle();await nextTick();expect(h.vm.recycleMode).toBe(true);h.unmount()})
  it('does not let a slow folder response overwrite a newer selection',async()=>{const h=await mount();let resolveOld!:(value:any)=>void,resolveNew!:(value:any)=>void;vi.mocked(listFiles).mockReturnValueOnce(new Promise(resolve=>{resolveOld=resolve})).mockReturnValueOnce(new Promise(resolve=>{resolveNew=resolve}));const old={...docs,id:72,folderName:'旧目录'},newer={...docs,id:73,folderName:'新目录'},startFiles=vi.mocked(listFiles).mock.calls.length,startFolders=vi.mocked(listFolders).mock.calls.length;h.vm.selectFolder(old,[old]);const oldFileSignal=vi.mocked(listFiles).mock.calls[startFiles][1]!,oldFolderSignal=vi.mocked(listFolders).mock.calls[startFolders][2]!;h.vm.selectFolder(newer,[newer]);expect(oldFileSignal.aborted).toBe(true);expect(oldFolderSignal.aborted).toBe(true);expect(listFiles).toHaveBeenLastCalledWith(expect.objectContaining({folderId:73}),expect.any(AbortSignal));expect(listFolders).toHaveBeenLastCalledWith(7,73,expect.any(AbortSignal));resolveNew({data:{items:[{...file,id:11,displayName:'new.txt'}],total:1}});await flush();resolveOld({data:{items:[{...file,id:10,displayName:'old.txt'}],total:1}});await flush();expect(h.vm.files.map((x:typeof file)=>x.displayName)).toEqual(['new.txt']);h.unmount()})
  it('does not let a slow detail response replace the latest file',async()=>{const h=await mount();let resolveOld!:(value:any)=>void,resolveNew!:(value:any)=>void;vi.mocked(getFile).mockReturnValueOnce(new Promise(resolve=>{resolveOld=resolve})).mockReturnValueOnce(new Promise(resolve=>{resolveNew=resolve}));const start=vi.mocked(getFile).mock.calls.length;void h.vm.selectFile({...file,id:10});const oldSignal=vi.mocked(getFile).mock.calls[start][1]!;void h.vm.selectFile({...file,id:11});expect(oldSignal.aborted).toBe(true);expect(getFile).toHaveBeenLastCalledWith(11,expect.any(AbortSignal));resolveNew({data:{...detail,id:11,displayName:'new.txt'}});await flush();resolveOld({data:{...detail,id:10,displayName:'old.txt'}});await flush();expect(h.vm.detail.displayName).toBe('new.txt');h.unmount()})
  it('aborts initial project loading and never selects a late project after unmount',async()=>{let resolve!:(value:any)=>void;vi.mocked(listProjects).mockReturnValueOnce(new Promise(done=>{resolve=done}));const h=await mount(),signal=vi.mocked(listProjects).mock.calls[0][1]!;h.unmount();expect(signal.aborted).toBe(true);resolve({data:{items:[project],total:1}});await flush();expect(listFolders).not.toHaveBeenCalled();expect(listFiles).not.toHaveBeenCalled();expect(latestMonthlyBill).not.toHaveBeenCalled()})
  it('aborts an in-flight detail request when the page unmounts',async()=>{const h=await mount();let resolve!:(value:any)=>void;vi.mocked(getFile).mockReturnValueOnce(new Promise(done=>{resolve=done}));void h.vm.selectFile(file);const signal=vi.mocked(getFile).mock.calls.at(-1)![1]!;h.unmount();expect(signal.aborted).toBe(true);resolve({data:detail});await flush()})
  it('aborts an in-flight project bill request when the page unmounts',async()=>{let resolve!:(value:any)=>void;vi.mocked(latestMonthlyBill).mockReturnValueOnce(new Promise(done=>{resolve=done}));const h=await mount(['aws:file:list','aws:bill:list']);const signal=vi.mocked(latestMonthlyBill).mock.calls[0][1]!;h.unmount();expect(signal.aborted).toBe(true);resolve({data:{items:[],total:0,estimate:true,disclaimer:'估算'}});await flush()})
  it('aborts a moving-target tree load and ignores its late resolve on unmount',async()=>{const h=await mount();let finish!:(value:any)=>void;vi.mocked(listFolders).mockReturnValueOnce(new Promise(done=>{finish=done}));const resolve=vi.fn();void h.vm.loadMoveTree({level:1,data:docs},resolve);const signal=vi.mocked(listFolders).mock.calls.at(-1)![2]!;h.unmount();expect(signal.aborted).toBe(true);finish({data:[docs]});await flush();expect(resolve).not.toHaveBeenCalled()})
  it('aborts a moving-target tree load when its dialog closes',async()=>{const h=await mount();let finish!:(value:any)=>void;vi.mocked(listFolders).mockReturnValueOnce(new Promise(done=>{finish=done}));const resolve=vi.fn();h.vm.moveDialog=true;await nextTick();void h.vm.loadMoveTree({level:1,data:docs},resolve);const signal=vi.mocked(listFolders).mock.calls.at(-1)![2]!;h.vm.moveDialog=false;await nextTick();expect(signal.aborted).toBe(true);finish({data:[docs]});await flush();expect(resolve).not.toHaveBeenCalled();h.unmount()})
  it('shows confirming and slow verification separately from transfer and hides transfer abort controls',async()=>{
    const confirming={...file,id:12,status:'UPLOADING' as const,uploadProgress:{phase:'CONFIRMING' as const,elapsedSeconds:8}}
    const verifying={...file,id:13,status:'UPLOADING' as const,uploadProgress:{phase:'VERIFYING' as const,method:'S3_BATCH' as const,elapsedSeconds:95,slow:true,errorCode:'CHECK_PENDING'}}
    vi.mocked(listFiles).mockResolvedValue({data:{items:[confirming,verifying],total:2}})
    vi.mocked(getFile).mockResolvedValue({data:{...detail,...verifying}})
    const h=await mount();await flush();expect(h.host.textContent).toContain('上传已完成 · 确认中');expect(h.host.textContent).toContain('上传已完成 · 校验中')
    expect(h.host.textContent).toContain('95 秒');expect(h.host.textContent).toContain('联系管理员检查校验任务');expect(h.host.textContent).not.toContain('终止上传')
    await h.vm.selectFile(verifying);await flush();expect(h.host.querySelector('.detail-pane')?.textContent).toContain('批量校验任务');h.unmount()
  })

  it('refreshes selected in-flight detail when the refreshed table reports availability',async()=>{
    const uploading={...file,status:'UPLOADING' as const,uploadProgress:{phase:'VERIFYING' as const}}
    vi.mocked(listFiles).mockResolvedValue({data:{items:[uploading],total:1}});vi.mocked(getFile).mockResolvedValue({data:{...detail,...uploading}})
    const h=await mount();await h.vm.selectFile(uploading);expect(h.vm.detail.status).toBe('UPLOADING')
    vi.mocked(listFiles).mockResolvedValue({data:{items:[file],total:1}});vi.mocked(getFile).mockResolvedValue({data:detail})
    ;(h.host.querySelector('button.refresh') as HTMLButtonElement).click()
    await vi.waitFor(()=>expect(h.vm.detail.status).toBe('AVAILABLE'));h.unmount()
  })

  it('does not let background content refresh cancel a newer pending detail selection',async()=>{
    const uploading={...file,status:'UPLOADING' as const,uploadProgress:{phase:'VERIFYING' as const}}
    vi.mocked(listFiles).mockResolvedValue({data:{items:[uploading],total:1}});vi.mocked(getFile).mockResolvedValue({data:{...detail,...uploading}})
    const h=await mount();await h.vm.selectFile(uploading)
    let finish!:(value:any)=>void;vi.mocked(getFile).mockReturnValueOnce(new Promise(resolve=>{finish=resolve}));void h.vm.selectFile({...file,id:10})
    const newerSignal=vi.mocked(getFile).mock.calls.at(-1)![1]!
    vi.mocked(listFiles).mockResolvedValue({data:{items:[file],total:1}});(h.host.querySelector('button.refresh') as HTMLButtonElement).click();await flush();await flush()
    expect(newerSignal.aborted).toBe(false);finish({data:{...detail,id:10}});await flush();expect(h.vm.detail.id).toBe(10);h.unmount()
  })

})
