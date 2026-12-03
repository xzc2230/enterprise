import {describe,expect,it} from 'vitest'
import {storageVerificationState} from './verification'
describe('storage verification state',()=>{
  it('treats readonly as success with a limited scope',()=>{
    const state=storageVerificationState({lastTestResult:'REACHABLE_READ_ONLY',cleanupPending:false})
    expect(state.label).toBe('只读验证成功');expect(state.description).toContain('不会自动')
  })
  it('never hides cleanup behind a successful connection test',()=>{
    expect(storageVerificationState({lastTestResult:'REACHABLE_READ_ONLY',cleanupPending:true}).label).toBe('待清理探针')
  })
  it('distinguishes capability verification from file availability',()=>{
    expect(storageVerificationState({lastTestResult:'CAPABILITY_VERIFIED',cleanupPending:false}).description).toContain('文件仍须')
  })
})
