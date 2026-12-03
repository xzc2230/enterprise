import { beforeEach, describe, expect, it, vi } from 'vitest'
import request from '@/utils/request'
import { buildStoragePayload, saveStorageConfig, validCredentialPair, diagnoseStorageConfig, cleanupStorageProbe } from '@/api/aws/storage'
import type { AwsStorageConfig, StorageConfigInput } from '@/types/aws'

vi.mock('@/utils/request',()=>({default:vi.fn().mockResolvedValue({data:{}})}))

const input:StorageConfigInput={name:'primary',region:'ap-southeast-1',bucket:'files',provider:'AWS_S3',pathStyleAccess:false,status:'ENABLED',accessKey:'AKIA',secretKey:'secret'}
const existing:AwsStorageConfig={id:1,...input,credentialsConfigured:true,accountId:'1',destinationLocked:false,disableAllowed:true} as AwsStorageConfig

describe('storage request payload',()=>{
  beforeEach(()=>vi.clearAllMocks())
  it('allows the backend diagnostic and cleanup deadline to finish',()=>{void diagnoseStorageConfig(3);void cleanupStorageProbe(3);expect(request).toHaveBeenCalledWith(expect.objectContaining({url:'/api/aws/storage-configs/3/diagnostics',timeout:60000}));expect(request).toHaveBeenCalledWith(expect.objectContaining({url:'/api/aws/storage-configs/3/cleanup',timeout:60000}))})
  it('never sends verifyCleanupAccess on create',()=>expect(buildStoragePayload(input,undefined,true)).not.toHaveProperty('verifyCleanupAccess'))
  it('omits cleanup verification during an ordinary edit',()=>expect(buildStoragePayload({...input,accessKey:'',secretKey:''},existing,true)).not.toHaveProperty('verifyCleanupAccess'))
  it('sends cleanup verification only for an explicit credential rotation',()=>expect(buildStoragePayload(input,existing,true)).toMatchObject({accessKey:'AKIA',secretKey:'secret',verifyCleanupAccess:true}))
  it('requires both credentials on create and does not issue a request when invalid',()=>{const invalid={...input,secretKey:''};expect(validCredentialPair(invalid,undefined)).toBe(false);expect(()=>saveStorageConfig(undefined,invalid,false)).toThrow('必须填写');expect(request).not.toHaveBeenCalled()})
  it('accepts an edit only when both credential fields are empty or both are supplied',()=>{expect(validCredentialPair({...input,accessKey:'',secretKey:''},existing)).toBe(true);const invalid={...input,secretKey:''};expect(validCredentialPair(invalid,existing)).toBe(false);expect(()=>saveStorageConfig(existing,invalid,false)).toThrow('同时填写');expect(request).not.toHaveBeenCalled()})
})
