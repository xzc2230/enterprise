import { beforeEach, describe, expect, it, vi } from 'vitest'
import request from '@/utils/request'
import { createProject, scheduleProjectCurrency, updateProject, updateProjectCurrency } from '@/api/aws/project'

vi.mock('@/utils/request',()=>({default:vi.fn().mockResolvedValue({data:{}})}))

describe('project request contracts',()=>{
  beforeEach(()=>vi.clearAllMocks())
  it('allows the 45 second binding verification to finish',async()=>{await createProject({merchantNo:'M1',projectCode:'APP',projectName:'应用',storageConfigId:2,currency:'USD',status:'ENABLED'});await updateProject(7,{projectName:'新名称',status:'ENABLED',storageConfigId:3});expect(request).toHaveBeenNthCalledWith(1,expect.objectContaining({timeout:60000}));expect(request).toHaveBeenNthCalledWith(2,expect.objectContaining({timeout:60000}))})
  it('creates with immutable identity and initial currency',async()=>{await createProject({merchantNo:'M1',projectCode:'APP',projectName:'应用',storageConfigId:2,currency:'USD',status:'ENABLED'});expect(request).toHaveBeenCalledWith(expect.objectContaining({data:{merchantNo:'M1',projectCode:'APP',projectName:'应用',storageConfigId:2,currency:'USD',status:'ENABLED'}}))})
  it('edits only mutable project fields',async()=>{await updateProject(7,{projectName:'新名称',status:'DISABLED',storageConfigId:3});expect(request).toHaveBeenCalledWith(expect.objectContaining({data:{projectName:'新名称',status:'DISABLED',storageConfigId:3}}));expect(vi.mocked(request).mock.calls[0][0].data).not.toHaveProperty('merchantNo');expect(vi.mocked(request).mock.calls[0][0].data).not.toHaveProperty('currency')})
  it('uses a separate effective-month currency request',async()=>{await updateProjectCurrency(7,{projectName:'应用',status:'ENABLED',currency:'CNY',currencyEffectiveFrom:'2027-01-01'});expect(request).toHaveBeenCalledWith(expect.objectContaining({data:expect.objectContaining({currency:'CNY',currencyEffectiveFrom:'2027-01-01'})}))})
  it('reloads mutable project fields immediately before scheduling currency',async()=>{vi.mocked(request).mockResolvedValueOnce({data:{id:7,projectName:'并发后的名称',status:'DISABLED'}} as never).mockResolvedValueOnce({data:{}} as never);await scheduleProjectCurrency(7,'CNY','2027-01-01');expect(request).toHaveBeenNthCalledWith(1,expect.objectContaining({url:'/api/aws/projects/7',method:'get'}));expect(request).toHaveBeenNthCalledWith(2,expect.objectContaining({method:'put',data:{projectName:'并发后的名称',status:'DISABLED',currency:'CNY',currencyEffectiveFrom:'2027-01-01'}}))})
})
