/* @vitest-environment jsdom */
import { createApp, nextTick, type ComponentPublicInstance } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus, { ElMessageBox } from 'element-plus'
import * as Icons from '@element-plus/icons-vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ReleaseForm from './components/ReleaseForm.vue'
import ReleasePage from './index.vue'
import { setupDirectives } from '@/directives/permission'
import { useAuthStore } from '@/stores/auth'
import { createRelease, copyRelease, listReleases, offlineRelease, publishRelease, updateRelease } from '@/api/aws/release'
import { listFiles } from '@/api/aws/file'
import { listProjects } from '@/api/aws/project'

vi.mock('@/api/aws/release',()=>({createRelease:vi.fn(),updateRelease:vi.fn(),publishRelease:vi.fn(),listReleases:vi.fn(),copyRelease:vi.fn(),offlineRelease:vi.fn()}))
vi.mock('@/api/aws/file',()=>({listFiles:vi.fn()}))
vi.mock('@/api/aws/project',()=>({listProjects:vi.fn()}))
const flush=()=>new Promise(resolve=>setTimeout(resolve,0))
const project={id:7,merchantNo:'M1',projectCode:'core',projectName:'核心',storageConfigId:1,currency:'USD',status:'ENABLED' as const,rootFolderId:70,storageBindingLocked:true}
const pkg={id:11,projectId:7,folderId:70,displayName:'app.apk',contentType:'application/octet-stream',sizeBytes:1024,status:'AVAILABLE' as const}
const manifest={id:12,projectId:7,folderId:70,displayName:'manifest.json',contentType:'application/json',sizeBytes:88,status:'AVAILABLE' as const}
const draft={id:3,releaseNo:'R3',projectId:7,platform:'android',channel:'stable',releaseType:'package' as const,version:'1.0.0',minVersion:'0.9.0',forceUpdate:false,redirectToStore:false,title:'',content:'',files:[{fileId:11,fileRole:'PACKAGE' as const,sortOrder:0,requiredFlag:true}],status:'DRAFT' as const}
const published={...draft,id:4,releaseNo:'R4',status:'PUBLISHED' as const,publishTime:'2026-01-01T00:00:00Z'}

function auth(){const pinia=createPinia();setActivePinia(pinia);const store=useAuthStore();store.accessToken='x';store.profileHydrated=true;store.permissions=['aws:release:list','aws:release:add','aws:release:edit','aws:release:publish','aws:release:offline'];return pinia}
async function mount(component:any,props:Record<string,unknown>={}){const pinia=auth(),host=document.createElement('div');document.body.append(host);const app=createApp(component,props).use(pinia).use(ElementPlus);Object.entries(Icons).forEach(([name,icon])=>app.component(name,icon));setupDirectives(app);const vm=app.mount(host) as ComponentPublicInstance&Record<string,any>;await flush();return{vm,host,unmount:()=>{app.unmount();host.remove()}}}

describe('release form',()=>{
  beforeEach(()=>{vi.clearAllMocks();vi.mocked(listFiles).mockResolvedValue({data:{items:[pkg,manifest],total:2}});vi.mocked(listProjects).mockResolvedValue({data:{items:[project],total:1}});vi.mocked(listReleases).mockResolvedValue({data:{items:[],total:0}});vi.mocked(createRelease).mockResolvedValue({data:draft});vi.mocked(updateRelease).mockResolvedValue({data:draft});vi.mocked(publishRelease).mockResolvedValue({data:published});vi.mocked(copyRelease).mockResolvedValue({data:{...draft,id:8}});vi.mocked(offlineRelease).mockResolvedValue({data:{...published,status:'OFFLINE'}})})
  it('only queries AVAILABLE files from its project and assigns the required package role',async()=>{const h=await mount(ReleaseForm,{projectId:7});expect(listFiles).toHaveBeenCalledWith(expect.objectContaining({projectId:7,status:'AVAILABLE'}),expect.any(AbortSignal));h.vm.toggleFile(pkg);expect(h.vm.form.files).toEqual([expect.objectContaining({fileId:11,fileRole:'PACKAGE'})]);h.vm.form.releaseType='hot';h.vm.normalizePrimaryRole();expect(h.vm.form.files[0].fileRole).toBe('MANIFEST');h.unmount()})
  it('saves a draft with project-scoped file roles',async()=>{const h=await mount(ReleaseForm,{projectId:7});Object.assign(h.vm.form,{version:'1.0.0',minVersion:'0.9.0',files:[{fileId:11,fileRole:'PACKAGE',sortOrder:0,requiredFlag:true}]});await h.vm.save(false);expect(createRelease).toHaveBeenCalledWith(expect.objectContaining({projectId:7,files:[expect.objectContaining({fileId:11,fileRole:'PACKAGE'})]}));h.unmount()})
  it('warns before publishing over an active platform/channel dimension',async()=>{vi.mocked(listReleases).mockResolvedValueOnce({data:{items:[published],total:1}});vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never);const h=await mount(ReleaseForm,{projectId:7,release:draft});await h.vm.save(true);expect(ElMessageBox.confirm).toHaveBeenCalledWith(expect.stringContaining('1.0.0'),expect.any(String),expect.any(Object));expect(publishRelease).toHaveBeenCalledWith(3);h.unmount()})
  it('renders published releases as immutable and directs changes through copy/offline',async()=>{const form=await mount(ReleaseForm,{projectId:7,release:published});expect(form.host.textContent).toContain('非草稿发布单不可修改');form.unmount();vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never);const page=await mount(ReleasePage);await flush();await page.vm.copy(published);expect(copyRelease).toHaveBeenCalledWith(4);await page.vm.offline(published);expect(offlineRelease).toHaveBeenCalledWith(4);page.unmount()})
  it('aborts a pending project file read when the form is disposed',async()=>{let finish!:(value:any)=>void;vi.mocked(listFiles).mockReturnValueOnce(new Promise(done=>{finish=done}));const h=await mount(ReleaseForm,{projectId:7}),signal=vi.mocked(listFiles).mock.calls[0][1]!;h.unmount();expect(signal.aborted).toBe(true);finish({data:{items:[pkg],total:1}});await nextTick()})
})
