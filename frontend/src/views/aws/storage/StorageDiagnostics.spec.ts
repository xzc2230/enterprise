/* @vitest-environment jsdom */
import {createApp} from 'vue'
import {createPinia,setActivePinia} from 'pinia'
import {createMemoryHistory,createRouter} from 'vue-router'
import ElementPlus, {ElMessageBox} from 'element-plus'
import * as Icons from '@element-plus/icons-vue'
import {beforeEach,describe,expect,it,vi} from 'vitest'
import StoragePage from './index.vue'
import Pagination from '@/components/Pagination/index.vue'
import {useAuthStore} from '@/stores/auth'
import {setupDirectives} from '@/directives/permission'
import {listStorageConfigs,diagnoseStorageConfig,cleanupStorageProbe,getStorageDeletionImpact,removeStorageConfig} from '@/api/aws/storage'
vi.mock('@/api/aws/storage',()=>({listStorageConfigs:vi.fn(),diagnoseStorageConfig:vi.fn(),cleanupStorageProbe:vi.fn(),getStorageDeletionImpact:vi.fn(),removeStorageConfig:vi.fn(),saveStorageConfig:vi.fn(),validCredentialPair:vi.fn()}))
const row={id:3,name:'test02',region:'ap-southeast-1',bucket:'test-bucket',provider:'AWS_S3',pathStyleAccess:true,status:'ENABLED',credentialsConfigured:true,destinationLocked:true,disableAllowed:false,cleanupPending:true}
const report={success:false,testedAt:'2026-12-03T06:30:00Z',message:'FORBIDDEN',readOnly:true,cleanupPending:true,steps:[{name:'连接与桶访问',operation:'s3:HeadBucket',requiredActions:['s3:ListBucket'],resource:'arn:aws:s3:::test-bucket',status:'FAILED',errorCode:'FORBIDDEN',awsRequestId:'aws-request-123',guidance:'检查 IAM 策略和桶策略 Deny',elapsedMs:100}]}
const flush=()=>new Promise(r=>setTimeout(r,0))
async function mount(permissions=['aws:storage:list','aws:storage:test']){const pinia=createPinia();setActivePinia(pinia);const auth=useAuthStore();auth.permissions=permissions;const router=createRouter({history:createMemoryHistory(),routes:[{path:'/',component:{template:'<div/>'}},{path:'/aws/permissions',component:{template:'<div/>'}}]});await router.push('/');const host=document.createElement('div');document.body.append(host);const app=createApp(StoragePage).use(pinia).use(router).use(ElementPlus).component('pagination',Pagination);Object.entries(Icons).forEach(([name,icon])=>app.component(name,icon));setupDirectives(app);app.mount(host);await flush();return{host,unmount(){app.unmount();host.remove()}}}
describe('storage diagnostics entry',()=>{
  beforeEach(()=>{vi.clearAllMocks();vi.mocked(listStorageConfigs).mockResolvedValue({data:{items:[row],total:1}} as never);vi.mocked(diagnoseStorageConfig).mockResolvedValue({data:report} as never)})
  it('has one test entry and never auto-cleans a pending probe',async()=>{const h=await mount();const tests=[...h.host.querySelectorAll('button')].filter(b=>b.textContent?.trim()==='测试配置');expect(tests).toHaveLength(1);expect([...h.host.querySelectorAll('button')].some(b=>b.textContent?.trim()==='清理探针')).toBe(false);tests[0].click();await flush();await flush();expect(diagnoseStorageConfig).toHaveBeenCalledWith(3);expect(cleanupStorageProbe).not.toHaveBeenCalled();expect(document.body.textContent).toContain('s3:ListBucket');expect(document.body.textContent).toContain('aws-request-123');expect(document.body.textContent).toContain('尚未验证的能力');h.unmount()})
  it('shows a failed request without inventing a missing permission',async()=>{vi.mocked(diagnoseStorageConfig).mockRejectedValue(new Error('诊断接口不可达'));const h=await mount();[...h.host.querySelectorAll('button')].find(b=>b.textContent?.trim()==='测试配置')!.click();await flush();await flush();expect(document.body.textContent).toContain('诊断接口不可达');expect(document.body.textContent).not.toContain('只读检查通过');h.unmount()})
  it('allows deletion of a bound configuration only after confirming its database impact',async()=>{
    vi.mocked(getStorageDeletionImpact).mockResolvedValue({data:{projects:2,folders:3,files:4,releases:5,bills:6}})
    const confirm=vi.spyOn(ElMessageBox,'confirm').mockRejectedValueOnce('cancel').mockResolvedValueOnce({action:'confirm'} as never)
    const h=await mount(['aws:storage:list','aws:storage:remove'])
    try{
      const button=[...h.host.querySelectorAll('button')].find(b=>b.textContent?.trim()==='删除')!
      expect(button.disabled).toBe(false)
      button.click()
      await flush()
      expect(confirm.mock.calls[0][0]).toContain('2 个项目')
      expect(confirm.mock.calls[0][0]).toContain('S3 桶和对象会保留')
      expect(removeStorageConfig).not.toHaveBeenCalled()
      button.click()
      await flush()
      expect(removeStorageConfig).toHaveBeenCalledExactlyOnceWith(3)
      expect(cleanupStorageProbe).not.toHaveBeenCalled()
    }finally{confirm.mockRestore();h.unmount()}
  })
})
