/* @vitest-environment jsdom */
import { createApp, type ComponentPublicInstance } from 'vue'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import ElementPlus, { ElMessageBox } from 'element-plus'
import * as Icons from '@element-plus/icons-vue'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import BillingPage from './index.vue'
import BillDetail from './detail.vue'
import { setupDirectives } from '@/directives/permission'
import { useAuthStore } from '@/stores/auth'
import { exportBill, freezeBill, getBill, getBillDetails, listBills, recalculateBill } from '@/api/aws/billing'
import { listProjects } from '@/api/aws/project'

vi.mock('@/api/aws/billing',()=>({listBills:vi.fn(),getBill:vi.fn(),getBillDetails:vi.fn(),recalculateBill:vi.fn(),freezeBill:vi.fn(),exportBill:vi.fn()}))
vi.mock('@/api/aws/project',()=>({listProjects:vi.fn()}))
const flush=()=>new Promise(resolve=>setTimeout(resolve,0))
const project={id:7,merchantNo:'M1',projectCode:'core',projectName:'核心',storageConfigId:1,currency:'USD',status:'ENABLED' as const,rootFolderId:70,storageBindingLocked:true}
const bill={id:5,projectId:7,periodType:'MONTH' as const,periodStart:'2026-01-01',periodEnd:'2026-01-31',currency:'USD',status:'CALCULATED' as const,totalAmount:'12.345',storageAmount:'10',requestAmount:'1',transferAmount:'1.345',calculatedAt:'2026-02-01T00:00:00Z',estimate:true,disclaimer:'平台估算账单，不等同于 AWS 官方结算单'}
const details={billId:5,currency:'USD',estimate:true as const,disclaimer:bill.disclaimer,items:[{item:'STORAGE_GB_DAY' as const,rawQuantity:'2147483648',unit:'BYTE_DAY',unitSize:'1073741824',unitPrice:'0.02',amount:'0.04',priceRuleId:9}]}
async function mount(component:any,path:string,permissions=['aws:bill:list','aws:bill:recalculate','aws:bill:freeze','aws:bill:export']){const pinia=createPinia();setActivePinia(pinia);const auth=useAuthStore();auth.accessToken='x';auth.profileHydrated=true;auth.permissions=permissions;const router=createRouter({history:createMemoryHistory(),routes:[{path:'/aws/bills',component:BillingPage},{path:'/aws/bills/:id',component:BillDetail}]});await router.push(path);const host=document.createElement('div');document.body.append(host);const app=createApp(component).use(pinia).use(router).use(ElementPlus);Object.entries(Icons).forEach(([name,icon])=>app.component(name,icon));setupDirectives(app);const vm=app.mount(host) as ComponentPublicInstance&Record<string,any>;await flush();return{vm,host,unmount:()=>{app.unmount();host.remove()}}}

describe('billing UI',()=>{
  beforeEach(()=>{vi.clearAllMocks();vi.mocked(listProjects).mockResolvedValue({data:{items:[project],total:1}});vi.mocked(listBills).mockResolvedValue({data:{items:[bill],total:1,estimate:true,disclaimer:bill.disclaimer}});vi.mocked(getBill).mockResolvedValue({data:bill});vi.mocked(getBillDetails).mockResolvedValue({data:details});vi.mocked(recalculateBill).mockResolvedValue({data:bill});vi.mocked(freezeBill).mockResolvedValue({data:{...bill,status:'FROZEN'}});vi.mocked(exportBill).mockResolvedValue(new Blob(['estimate,true']))})
  it('keeps the estimate disclaimer visible and sends merchant/project/period filters',async()=>{const h=await mount(BillingPage,'/aws/bills');expect(h.host.textContent).toContain('平台估算账单，不等同于 AWS 官方结算单');Object.assign(h.vm.query,{merchantNo:'M1',projectId:7,periodType:'MONTH'});h.vm.period=['2026-01-01','2026-01-31'];await h.vm.load();expect(listBills).toHaveBeenLastCalledWith(expect.objectContaining({merchantNo:'M1',projectId:7,periodType:'MONTH',periodStart:'2026-01-01',periodEnd:'2026-01-31'}),expect.any(AbortSignal));h.unmount()})
  it('shows raw quantity, unit, unit price, amount, currency and calculation time',async()=>{const h=await mount(BillDetail,'/aws/bills/5');expect(h.host.textContent).toContain('2147483648');expect(h.host.textContent).toContain('BYTE_DAY');expect(h.host.textContent).toContain('规则 #9');expect(h.host.textContent).toContain('USD');expect(h.host.textContent).toContain('2026');h.unmount()})
  it('allows recalculation for an unfrozen bill but rejects a frozen snapshot',async()=>{vi.spyOn(ElMessageBox,'confirm').mockResolvedValue({action:'confirm'} as never);const h=await mount(BillDetail,'/aws/bills/5');await h.vm.recalculate();expect(recalculateBill).toHaveBeenCalledWith(5,expect.any(String));h.vm.bill={...bill,status:'FROZEN'};await h.vm.recalculate();expect(recalculateBill).toHaveBeenCalledTimes(1);h.unmount()})
  it('only exposes export to an operator with export permission',async()=>{const reader=await mount(BillDetail,'/aws/bills/5',['aws:bill:list']);expect(reader.host.textContent).not.toContain('导出 CSV');reader.unmount();const exporter=await mount(BillDetail,'/aws/bills/5',['aws:bill:list','aws:bill:export']);expect(exporter.host.textContent).toContain('导出 CSV');exporter.unmount()})
  it('aborts bill and detail reads on route disposal',async()=>{let finishBill!:(value:any)=>void,finishDetails!:(value:any)=>void;vi.mocked(getBill).mockReturnValueOnce(new Promise(done=>{finishBill=done}));vi.mocked(getBillDetails).mockReturnValueOnce(new Promise(done=>{finishDetails=done}));const h=await mount(BillDetail,'/aws/bills/5'),billSignal=vi.mocked(getBill).mock.calls[0][1]!,detailsSignal=vi.mocked(getBillDetails).mock.calls[0][1]!;h.unmount();expect(billSignal.aborted).toBe(true);expect(detailsSignal.aborted).toBe(true);finishBill({data:bill});finishDetails({data:details});await flush()})
})
