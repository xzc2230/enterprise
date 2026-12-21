/* @vitest-environment jsdom */
import { createApp, nextTick, type ComponentPublicInstance } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus, { ElMessageBox } from 'element-plus'
import * as Icons from '@element-plus/icons-vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ReleaseForm from './components/ReleaseForm.vue'
import ReleasePage from './index.vue'
import FileDetail from '@/views/aws/files/components/FileDetail.vue'
import Pagination from '@/components/Pagination/index.vue'
import { setupDirectives } from '@/directives/permission'
import { useAuthStore } from '@/stores/auth'
import { createRelease, copyRelease, listReleases, offlineRelease, publishRelease, updateRelease, deleteRelease } from '@/api/aws/release'
import { getReleaseFile as getFile, listReleaseFiles as listFiles, listReleaseFolders as listFolders, listReleaseProjects as listProjects } from '@/api/version/workspace'


vi.mock('@/api/aws/release',()=>({createRelease:vi.fn(),updateRelease:vi.fn(),publishRelease:vi.fn(),listReleases:vi.fn(),copyRelease:vi.fn(),offlineRelease:vi.fn(),deleteRelease:vi.fn()}))
vi.mock('@/api/version/workspace',()=>({listReleaseFiles:vi.fn(),getReleaseFile:vi.fn(),listReleaseProjects:vi.fn(),listReleaseFolders:vi.fn().mockResolvedValue({data:[]})}))

const flush=()=>new Promise(resolve=>setTimeout(resolve,0))
const project={id:7,merchantNo:'M1',projectCode:'core',projectName:'核心',storageConfigId:1,currency:'USD',status:'ENABLED' as const,rootFolderId:70,storageBindingLocked:true}
const pkg={id:11,projectId:7,folderId:70,displayName:'app.apk',contentType:'application/octet-stream',sizeBytes:1024,status:'AVAILABLE' as const}
const manifest={id:12,projectId:7,folderId:70,displayName:'manifest.json',contentType:'application/json',sizeBytes:88,status:'AVAILABLE' as const}
const pkgDetail={...pkg,storageConfigId:1,region:'ap-southeast-1',bucket:'files',references:[{releaseId:3,releaseNo:'R3',status:'DRAFT',fileRole:'PACKAGE'}]}
const draft={id:3,releaseNo:'R3',projectId:7,platform:'android',channel:'stable',releaseType:'package' as const,version:'1.0.0',minVersion:'0.9.0',forceUpdate:false,redirectToStore:false,title:'',content:'',files:[{fileId:11,fileRole:'PACKAGE' as const,sortOrder:0,requiredFlag:true}],status:'DRAFT' as const}
const published={...draft,id:4,releaseNo:'R4',status:'PUBLISHED' as const,publishTime:'2026-01-01T00:00:00Z'}
const canceled=()=>Object.assign(new Error('canceled'),{code:'ERR_CANCELED',__CANCEL__:true})

function auth(){const pinia=createPinia();setActivePinia(pinia);const store=useAuthStore();store.accessToken='x';store.profileHydrated=true;store.permissions=['aws:release:list','aws:release:add','aws:release:edit','aws:release:publish','aws:release:offline'];return pinia}
async function mount(component:any,props:Record<string,unknown>={},permissions?:string[],router?:ReturnType<typeof createRouter>){
  const pinia=auth()
  if(permissions)useAuthStore(pinia).permissions=permissions
  const host=document.createElement('div')
  document.body.append(host)
  const app=createApp(component,props).use(pinia).use(ElementPlus)
  if(component===ReleasePage&&!router){
    router=createRouter({history:createMemoryHistory(),routes:[{path:'/',component:ReleasePage}]})
  }
  if(router){app.use(router);await router.isReady()}
  app.component('Pagination',Pagination)
  Object.entries(Icons).forEach(([name,icon])=>app.component(name,icon))
  setupDirectives(app)
  const vm=app.mount(host) as ComponentPublicInstance&Record<string,any>
  await flush()
  return{vm,host,unmount:()=>{app.unmount();host.remove()}}
}

describe('release form',()=>{
  it('opens the associated version when the file center link is clicked, even when the two IDs differ',async()=>{
    const router=createRouter({history:createMemoryHistory(),routes:[
      {path:'/',component:FileDetail},
      {path:'/version/config',name:'VersionConfig',component:ReleasePage}
    ]})
    const file=await mount(FileDetail,{file:pkgDetail},undefined,router)
    file.host.querySelector<HTMLAnchorElement>('a.reference')!.click()
    await vi.waitFor(()=>expect(router.currentRoute.value.query).toEqual({projectId:'7',releaseId:'3'}))
    file.unmount()
    const target={...draft,id:23,releaseId:3}
    vi.mocked(listReleases).mockResolvedValueOnce({data:{items:[{...draft,releaseId:99}],total:21}})
      .mockResolvedValueOnce({data:{items:[target],total:21}})
    const page=await mount(ReleasePage,{},undefined,router)
    await vi.waitFor(()=>expect(page.vm.editing).toMatchObject({id:23,releaseId:3}))
    expect(page.vm.drawer).toBe(true)
    page.unmount()
  })
  it('binds a newly verified upload as the draft primary file without deleting the previous file',async()=>{
    const h=await mount(ReleaseForm,{projectId:7,release:draft})
    await h.vm.uploadedFile({fileId:13,projectId:7})
    expect(getFile).toHaveBeenCalledWith(13,expect.any(AbortSignal))
    expect(h.vm.form.files).toEqual([expect.objectContaining({fileId:13,fileRole:'PACKAGE'})])
    h.unmount()
  })
  it('publishes an existing draft without requiring legacy edit permission',async()=>{
    vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never)
    const page=await mount(ReleasePage,{},['version:config:list','version:config:publish'])
    await page.vm.publish(draft)
    expect(publishRelease).toHaveBeenCalledWith(draft.id,expect.any(AbortSignal))
    expect(updateRelease).not.toHaveBeenCalled()
    page.unmount()
  })
  it('deletes only a confirmed draft through the shared page',async()=>{
    vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never)
    const page=await mount(ReleasePage)
    await page.vm.remove(draft)
    expect(deleteRelease).toHaveBeenCalledWith(draft.id,expect.any(AbortSignal))
    page.unmount()
  })
  it('keeps published releases when a delete action is attempted',async()=>{
    const page=await mount(ReleasePage)
    await page.vm.remove(published)
    expect(deleteRelease).not.toHaveBeenCalled()
    page.unmount()
  })
  it('lets legacy configuration roles save and publish through the shared form',async()=>{
    const h=await mount(ReleaseForm,{projectId:7})
    useAuthStore().permissions=['version:config:add','version:config:publish']
    await nextTick()
    expect(h.host.textContent).toContain('保存草稿')
    expect(h.host.textContent).toContain('保存并发布')
    h.unmount()
  })
  beforeEach(()=>{vi.clearAllMocks();vi.mocked(listFiles).mockResolvedValue({data:{items:[pkg,manifest],total:2}});vi.mocked(getFile).mockImplementation(async(id)=>({data:{...pkgDetail,id,displayName:id===12?'manifest.json':'app.apk',references:[{releaseId:id,releaseNo:`R${id}`,status:'DRAFT',fileRole:id===12?'MANIFEST':'PACKAGE'}]}}));vi.mocked(listProjects).mockResolvedValue({data:{items:[project],total:1}});vi.mocked(listReleases).mockResolvedValue({data:{items:[],total:0}});vi.mocked(createRelease).mockResolvedValue({data:draft});vi.mocked(updateRelease).mockResolvedValue({data:draft});vi.mocked(publishRelease).mockResolvedValue({data:published});vi.mocked(copyRelease).mockResolvedValue({data:{...draft,id:8}});vi.mocked(offlineRelease).mockResolvedValue({data:{...published,status:'OFFLINE'}})})
  it('only queries AVAILABLE files from its project and assigns the required package role',async()=>{const h=await mount(ReleaseForm,{projectId:7});expect(listFiles).toHaveBeenCalledWith(expect.objectContaining({projectId:7,status:'AVAILABLE'}),expect.any(AbortSignal));h.vm.toggleFile(pkg);expect(h.vm.form.files).toEqual([expect.objectContaining({fileId:11,fileRole:'PACKAGE'})]);h.vm.form.releaseType='hot';h.vm.normalizePrimaryRole();expect(h.vm.form.files[0].fileRole).toBe('MANIFEST');h.unmount()})
  it('saves a draft with project-scoped file roles',async()=>{const h=await mount(ReleaseForm,{projectId:7});Object.assign(h.vm.form,{version:'1.0.0',minVersion:'0.9.0',files:[{fileId:11,fileRole:'PACKAGE',sortOrder:0,requiredFlag:true}]});await h.vm.save(false);expect(createRelease).toHaveBeenCalledWith(expect.objectContaining({projectId:7,files:[expect.objectContaining({fileId:11,fileRole:'PACKAGE'})]}),expect.any(AbortSignal));h.unmount()})
  it('warns before publishing over an active platform/channel dimension',async()=>{vi.mocked(listReleases).mockResolvedValueOnce({data:{items:[published],total:1}});vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never);const h=await mount(ReleaseForm,{projectId:7,release:draft});await h.vm.save(true);expect(ElMessageBox.confirm).toHaveBeenCalledWith(expect.stringContaining('1.0.0'),expect.any(String),expect.any(Object));expect(publishRelease).toHaveBeenCalledWith(3,expect.any(AbortSignal));h.unmount()})
  it('keeps the form open and emits no terminal event when publish fails, then retries the same draft',async()=>{const saved=vi.fn(),publishedEvent=vi.fn();vi.mocked(publishRelease).mockRejectedValueOnce(new Error('publish failed')).mockResolvedValueOnce({data:published});const h=await mount(ReleaseForm,{projectId:7,onSaved:saved,onPublished:publishedEvent});Object.assign(h.vm.form,{version:'1.0.0',minVersion:'0.9.0',files:[{fileId:11,fileRole:'PACKAGE',sortOrder:0,requiredFlag:true}]});await expect(h.vm.save(true)).rejects.toThrow('publish failed');expect(saved).not.toHaveBeenCalled();expect(publishedEvent).not.toHaveBeenCalled();expect(h.vm.persistedId).toBe(3);await h.vm.save(true);expect(createRelease).toHaveBeenCalledTimes(1);expect(updateRelease).toHaveBeenCalledWith(3,expect.any(Object),expect.any(AbortSignal));expect(publishedEvent).toHaveBeenCalledWith(4);h.unmount()})
  it('searches every release page before deciding whether an active dimension will be replaced',async()=>{const older=Array.from({length:200},(_,index)=>({...draft,id:1000+index,releaseNo:`R${index}`,status:'OFFLINE' as const}));vi.mocked(listReleases).mockResolvedValueOnce({data:{items:older,total:201}}).mockResolvedValueOnce({data:{items:[published],total:201}});vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never);const h=await mount(ReleaseForm,{projectId:7,release:draft});await h.vm.save(true);expect(listReleases).toHaveBeenNthCalledWith(2,expect.objectContaining({page:2,pageSize:200}),expect.any(AbortSignal));expect(ElMessageBox.confirm).toHaveBeenCalled();h.unmount()})
  it('treats active-dimension confirmation cancellation as a normal no-op',async()=>{vi.mocked(listReleases).mockResolvedValueOnce({data:{items:[published],total:1}});vi.spyOn(ElMessageBox,'confirm').mockRejectedValueOnce('cancel');const h=await mount(ReleaseForm,{projectId:7,release:draft});await expect(h.vm.save(true)).resolves.toBeUndefined();expect(updateRelease).not.toHaveBeenCalled();expect(publishRelease).not.toHaveBeenCalled();h.unmount()})
  it('shows actual references and blocks recycled current files',async()=>{vi.mocked(getFile).mockResolvedValueOnce({data:{...pkgDetail,status:'RECYCLED',recycledAt:'2026-01-01T00:00:00Z',purgeAfter:'2026-01-31T00:00:00Z'}});const h=await mount(ReleaseForm,{projectId:7,release:draft});await flush();expect(h.host.textContent).toContain('R3 · PACKAGE');await h.vm.save(true);expect(publishRelease).not.toHaveBeenCalled();h.unmount()})
  it('keeps selected file details and references while saving across file pages',async()=>{const h=await mount(ReleaseForm,{projectId:7});expect(h.host.textContent).toContain('R11 · PACKAGE');h.vm.toggleFile(pkg);vi.mocked(listFiles).mockResolvedValueOnce({data:{items:[manifest],total:2}});h.vm.filePage=2;await h.vm.loadFiles();expect(h.vm.candidateCache.get(11).status).toBe('AVAILABLE');Object.assign(h.vm.form,{version:'1.0.0',minVersion:'0.9.0'});await h.vm.save(false);expect(createRelease).toHaveBeenCalledWith(expect.objectContaining({files:[expect.objectContaining({fileId:11})]}),expect.any(AbortSignal));h.unmount()})
  it('shows selectable directory results before details finish and ignores canceled detail responses',async()=>{
    let finishDetail!:(value:{data:Omit<typeof pkgDetail,'status'>&{status:'RECYCLED'}})=>void
    vi.mocked(getFile).mockImplementationOnce(()=>new Promise(resolve=>{finishDetail=resolve}))
    const h=await mount(ReleaseForm,{projectId:7})
    try {
      const table=h.host.querySelector('.release-directory-files')!
      const initialRow=[...table.querySelectorAll('tbody tr')].find(row=>row.textContent?.includes(pkg.displayName))
      expect(initialRow).toBeDefined()
      const checkbox=initialRow!.querySelector<HTMLInputElement>('input[type=checkbox]')!
      expect(checkbox.disabled).toBe(false)
      checkbox.click()
      expect(h.vm.form.files[0].fileId).toBe(pkg.id)
      const staleSignal=vi.mocked(getFile).mock.calls[0][1]!
      vi.mocked(listFiles).mockResolvedValueOnce({data:{items:[manifest],total:1}})
      h.vm.filePage=2
      await h.vm.loadFiles()
      expect(staleSignal.aborted).toBe(true)
      finishDetail({data:{...pkgDetail,status:'RECYCLED'}})
      await flush()
      expect(table.textContent).toContain(manifest.displayName)
      expect(table.textContent).not.toContain(pkg.displayName)
      expect(h.vm.candidateCache.get(pkg.id).status).toBe('AVAILABLE')
    } finally {
      h.unmount()
    }
  })
  it('browses the project directory tree and keeps files selected from more than one folder',async()=>{
    const packages={id:71,projectId:7,parentId:70,folderName:'安装包目录',depth:1,status:'ACTIVE' as const}
    const updates={id:72,projectId:7,parentId:71,folderName:'更新资源目录',depth:2,status:'ACTIVE' as const}
    const folderPackage={...pkg,folderId:packages.id}
    const folderManifest={...manifest,folderId:updates.id}
    vi.mocked(listFolders).mockImplementation(async(_projectId,parentId)=>({data:parentId===70?[packages]:parentId===71?[updates]:[]}))
    vi.mocked(listFiles).mockImplementation(async({folderId})=>{
      const items=folderId===packages.id?[folderPackage]:folderId===updates.id?[folderManifest]:[]
      return {data:{items,total:items.length}}
    })
    vi.mocked(getFile).mockImplementation(async id=>({data:{...pkgDetail,...(id===pkg.id?folderPackage:folderManifest)}}))
    const h=await mount(ReleaseForm,{projectId:7,project},['version:config:list','version:config:add'])
    try {
      const folderNode=(name:string)=>[...h.host.querySelectorAll<HTMLElement>('.folder-node')].find(node=>node.textContent?.trim()===name)
      const currentTable=()=>h.host.querySelector('.release-directory-files')!
      const selectFile=async(name:string)=>{
        const record=()=>[...currentTable().querySelectorAll('tbody tr')].find(row=>row.textContent?.includes(name))
        await vi.waitFor(()=>expect(record()).toBeDefined())
        record()!.querySelector<HTMLInputElement>('input[type=checkbox]')!.click()
        await flush()
      }
      await vi.waitFor(()=>expect(folderNode('安装包目录')).toBeDefined())
      expect(listFolders).toHaveBeenCalledWith(7,70,expect.any(AbortSignal))
      folderNode('安装包目录')!.click()
      await selectFile('app.apk')
      expect(listFiles).toHaveBeenLastCalledWith(expect.objectContaining({projectId:7,folderId:71,status:'AVAILABLE',page:1}),expect.any(AbortSignal))
      h.vm.filePage=2
      await vi.waitFor(()=>expect(folderNode('更新资源目录')).toBeDefined())
      folderNode('更新资源目录')!.click()
      await selectFile('manifest.json')
      expect(listFiles).toHaveBeenLastCalledWith(expect.objectContaining({projectId:7,folderId:72,status:'AVAILABLE',page:1}),expect.any(AbortSignal))
      expect(currentTable().textContent).not.toContain('app.apk')
      expect(h.host.querySelector('.release-selected-files')?.textContent).toContain('app.apk')
      expect(h.host.querySelector('.release-selected-files')?.textContent).toContain('核心 / 安装包目录 / 更新资源目录')
      expect(h.vm.form.files).toEqual([
        expect.objectContaining({fileId:11,fileRole:'PACKAGE'}),
        expect.objectContaining({fileId:12,fileRole:'RESOURCE'}),
      ])
      Object.assign(h.vm.form,{version:'1.0.0',minVersion:'0.9.0'})
      await h.vm.save(false)
      expect(createRelease).toHaveBeenCalledWith(expect.objectContaining({projectId:7,files:[
        expect.objectContaining({fileId:11,sortOrder:0}),expect.objectContaining({fileId:12,sortOrder:1}),
      ]}),expect.any(AbortSignal))
    } finally {
      h.unmount()
    }
  },20000)
  it('renders published releases as immutable and directs changes through copy/offline',async()=>{const form=await mount(ReleaseForm,{projectId:7,release:published});expect(form.host.textContent).toContain('非草稿发布单不可修改');form.unmount();vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never);const page=await mount(ReleasePage);await flush();await page.vm.copy(published);expect(copyRelease).toHaveBeenCalledWith(4,expect.any(AbortSignal));await page.vm.offline(published);expect(offlineRelease).toHaveBeenCalledWith(4,expect.any(AbortSignal));page.unmount()})
  it('swallows an aborted save or publish instead of leaking an unhandled rejection',async()=>{vi.mocked(createRelease).mockImplementationOnce((_data,signal)=>new Promise((_resolve,reject)=>signal?.addEventListener('abort',()=>reject(canceled()),{once:true})));const draftForm=await mount(ReleaseForm,{projectId:7});draftForm.vm.toggleFile(pkg);Object.assign(draftForm.vm.form,{version:'1.0.0',minVersion:'0.9.0'});const saving=draftForm.vm.save(false);await flush();const saveSignal=vi.mocked(createRelease).mock.calls[0][1]!;draftForm.unmount();expect(saveSignal.aborted).toBe(true);await expect(saving).resolves.toBeUndefined();vi.mocked(publishRelease).mockImplementationOnce((_id,signal)=>new Promise((_resolve,reject)=>signal?.addEventListener('abort',()=>reject(canceled()),{once:true})));const publishForm=await mount(ReleaseForm,{projectId:7,release:draft}),publishing=publishForm.vm.save(true);await flush();const publishSignal=vi.mocked(publishRelease).mock.calls[0][1]!;publishForm.unmount();expect(publishSignal.aborted).toBe(true);await expect(publishing).resolves.toBeUndefined()})
  it('cancels copy and does not open an editor after the release page is disposed',async()=>{vi.mocked(copyRelease).mockImplementationOnce((_id,signal)=>new Promise((_resolve,reject)=>signal?.addEventListener('abort',()=>reject(canceled()),{once:true})));const page=await mount(ReleasePage),pending=page.vm.copy(published);const signal=vi.mocked(copyRelease).mock.calls[0][1]!;page.unmount();expect(signal.aborted).toBe(true);await expect(pending).resolves.toBeUndefined();expect(page.vm.drawer).toBe(false)})
  it('cancels offline and does not reload after the release page is disposed',async()=>{vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never);vi.mocked(offlineRelease).mockImplementationOnce((_id,signal)=>new Promise((_resolve,reject)=>signal?.addEventListener('abort',()=>reject(canceled()),{once:true})));const page=await mount(ReleasePage),before=vi.mocked(listReleases).mock.calls.length,pending=page.vm.offline(published);await flush();const signal=vi.mocked(offlineRelease).mock.calls[0][1]!;page.unmount();expect(signal.aborted).toBe(true);await expect(pending).resolves.toBeUndefined();expect(listReleases).toHaveBeenCalledTimes(before)})
  it('treats offline confirmation cancellation as a normal no-op',async()=>{vi.spyOn(ElMessageBox,'confirm').mockRejectedValueOnce('cancel');const page=await mount(ReleasePage);await expect(page.vm.offline(published)).resolves.toBeUndefined();expect(offlineRelease).not.toHaveBeenCalled();expect(page.vm.actionBusy).toBe(false);page.unmount()})
  it('does not let offline or another copy preempt an in-flight copy',async()=>{let finish!:(value:any)=>void;vi.mocked(copyRelease).mockReturnValueOnce(new Promise(done=>{finish=done}));const page=await mount(ReleasePage),pending=page.vm.copy(published);const signal=vi.mocked(copyRelease).mock.calls[0][1]!;await page.vm.offline(published);await page.vm.copy(published);expect(signal.aborted).toBe(false);expect(copyRelease).toHaveBeenCalledTimes(1);expect(offlineRelease).not.toHaveBeenCalled();finish({data:{...draft,id:8}});await pending;expect(page.vm.actionBusy).toBe(false);page.unmount()})
  it('aborts a pending project file read when the form is disposed',async()=>{let finish!:(value:any)=>void;vi.mocked(listFiles).mockReturnValueOnce(new Promise(done=>{finish=done}));const h=await mount(ReleaseForm,{projectId:7}),signal=vi.mocked(listFiles).mock.calls[0][1]!;h.unmount();expect(signal.aborted).toBe(true);finish({data:{items:[pkg],total:1}});await nextTick()})
})
