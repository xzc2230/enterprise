/* @vitest-environment jsdom */
import {createApp} from 'vue'
import {createPinia,setActivePinia} from 'pinia'
import {createMemoryHistory,createRouter} from 'vue-router'
import ElementPlus from 'element-plus'
import {beforeEach,describe,expect,it,vi} from 'vitest'
import PermissionGuide from './PermissionGuide.vue'
import {getStorageConfig,getStorageIdentity} from '@/api/aws/storage'
import {listProjects} from '@/api/aws/project'
import {useAuthStore} from '@/stores/auth'
vi.mock('@/api/aws/storage',()=>({getStorageConfig:vi.fn(),getStorageIdentity:vi.fn()}))
vi.mock('@/api/aws/project',()=>({listProjects:vi.fn()}))
const flush=()=>new Promise(r=>setTimeout(r,0))
async function mount(){const pinia=createPinia();setActivePinia(pinia);useAuthStore().permissions=['aws:storage:list','aws:storage:test','aws:project:list'];const router=createRouter({history:createMemoryHistory(),routes:[{path:'/aws/permissions',component:{template:'<div/>'}}]});await router.push('/aws/permissions?configId=3');const host=document.createElement('div');document.body.append(host);const app=createApp(PermissionGuide).use(pinia).use(router).use(ElementPlus);app.mount(host);await flush();await flush();return{host,field(name:string){const group=[...host.querySelectorAll('.el-form-item')].find(el=>el.querySelector('label')?.textContent?.trim()===name);return group?.querySelector('input') as HTMLInputElement},unmount(){app.unmount();host.remove()}}}
describe('permission guide identity',()=>{
  beforeEach(()=>{vi.clearAllMocks();vi.mocked(getStorageConfig).mockResolvedValue({data:{id:3,accountId:'123456789012',bucket:'test-bucket',region:'ap-southeast-1'}} as never);vi.mocked(getStorageIdentity).mockResolvedValue({data:{success:true,accountId:'123456789012',principalArn:'arn:aws:iam::123456789012:user/team/app',roleName:'ActualChecksumRole'}} as never);vi.mocked(listProjects).mockResolvedValue({data:{items:[{storageConfigId:3,merchantNo:'demo',projectCode:'app'}],total:1}} as never)})
  it('autofills the real user ARN and generates JSON without manual ARN input',async()=>{const h=await mount();expect(getStorageIdentity).toHaveBeenCalledWith(3);expect(h.field('应用主体 ARN（Access Key 实际所属用户）').value).toBe('arn:aws:iam::123456789012:user/team/app');expect(h.field('校验角色名称 / 路径').value).toBe('ActualChecksumRole');expect(h.host.textContent).toContain('应用运行策略');expect(h.host.textContent).toContain('12 位数字');h.unmount()})
  it('generates a new ARN from account ID and IAM username/path and marks it unverified',async()=>{const h=await mount();const name=h.field('应用 IAM 用户名 / 路径');expect(name).toBeTruthy();name.value='new-user';name.dispatchEvent(new Event('input',{bubbles:true}));await flush();expect(h.field('应用主体 ARN（Access Key 实际所属用户）').value).toBe('arn:aws:iam::123456789012:user/new-user');expect(h.host.textContent).toContain('未通过 AWS 身份核验');h.unmount()})
  it('keeps ARN empty when identity lookup fails rather than guessing a username',async()=>{vi.mocked(getStorageIdentity).mockResolvedValue({data:{success:false,errorCode:'TIMEOUT',roleName:'ActualChecksumRole'}} as never);const h=await mount();expect(h.field('应用主体 ARN（Access Key 实际所属用户）').value).toBe('');expect(h.host.textContent).toContain('TIMEOUT');expect(h.host.textContent).toContain('aws sts get-caller-identity');h.unmount()})
  it('describes streaming for every new upload and reserves Batch guidance for migrations and history',async()=>{const h=await mount();expect(h.host.textContent).toContain('所有大小的新上传');expect(h.host.textContent).toContain('后台流式校验');expect(h.host.textContent).toContain('迁移与历史 Batch');expect(h.host.textContent).not.toContain('较大文件或已有 Batch 任务');h.unmount()})

})
