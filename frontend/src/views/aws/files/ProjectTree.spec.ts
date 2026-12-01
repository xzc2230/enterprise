/* @vitest-environment jsdom */
import { createApp, type ComponentPublicInstance } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus from 'element-plus'
import * as Icons from '@element-plus/icons-vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import ProjectTree from './components/ProjectTree.vue'
import { listFolders } from '@/api/aws/folder'

vi.mock('@/api/aws/folder',()=>({listFolders:vi.fn()}))
const project={id:7,merchantNo:'M1',projectCode:'core',projectName:'核心项目',storageConfigId:2,currency:'USD',status:'ENABLED' as const,rootFolderId:70,storageBindingLocked:true}
const project2={...project,id:8,projectCode:'next',projectName:'新项目',rootFolderId:80}
const docs={id:71,projectId:7,parentId:70,folderName:'文档',depth:1,status:'ACTIVE' as const}
const flush=()=>new Promise(resolve=>setTimeout(resolve,0))

async function mount(){const pinia=createPinia();setActivePinia(pinia);const router=createRouter({history:createMemoryHistory(),routes:[{path:'/',component:{template:'<div/>'}},{path:'/aws/storage',component:{template:'<div/>'}}]});await router.push('/');const host=document.createElement('div');document.body.append(host);const app=createApp(ProjectTree,{projects:[project,project2],projectId:7,folderId:70}).use(pinia).use(router).use(ElementPlus);Object.entries(Icons).forEach(([name,icon])=>app.component(name,icon));const vm=app.mount(host) as ComponentPublicInstance&Record<string,any>;await flush();return{vm,unmount:()=>{app.unmount();host.remove()}}}

describe('project lazy folder tree lifecycle',()=>{
  beforeEach(()=>{vi.clearAllMocks();vi.mocked(listFolders).mockResolvedValue({data:[docs]})})
  it('aborts an outstanding lazy load and never resolves a destroyed tree',async()=>{const h=await mount();let finish!:(value:any)=>void;vi.mocked(listFolders).mockReturnValueOnce(new Promise(done=>{finish=done}));const resolve=vi.fn();void h.vm.loadNode({level:1,data:docs},resolve);const signal=vi.mocked(listFolders).mock.calls.at(-1)![2]!;h.unmount();expect(signal.aborted).toBe(true);finish({data:[docs]});await flush();expect(resolve).not.toHaveBeenCalled()})
  it('aborts outstanding lazy loads immediately when another project is selected',async()=>{const h=await mount();let finish!:(value:any)=>void;vi.mocked(listFolders).mockReturnValueOnce(new Promise(done=>{finish=done}));const resolve=vi.fn();void h.vm.loadNode({level:1,data:docs},resolve);const signal=vi.mocked(listFolders).mock.calls.at(-1)![2]!;h.vm.selectProject(8);expect(signal.aborted).toBe(true);finish({data:[docs]});await flush();expect(resolve).not.toHaveBeenCalled();h.unmount()})
})
