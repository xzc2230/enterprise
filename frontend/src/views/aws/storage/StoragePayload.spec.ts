import { describe, expect, it } from 'vitest'
import { buildStoragePayload } from '@/api/aws/storage'
import type { AwsStorageConfig, StorageConfigInput } from '@/types/aws'

const input:StorageConfigInput={name:'primary',region:'ap-southeast-1',bucket:'files',provider:'AWS_S3',pathStyleAccess:false,status:'ENABLED',accessKey:'AKIA',secretKey:'secret'}
const existing:AwsStorageConfig={id:1,...input,credentialsConfigured:true,accountId:'1',destinationLocked:false,disableAllowed:true} as AwsStorageConfig

describe('storage request payload',()=>{
  it('never sends verifyCleanupAccess on create',()=>expect(buildStoragePayload(input,undefined,true)).not.toHaveProperty('verifyCleanupAccess'))
  it('omits cleanup verification during an ordinary edit',()=>expect(buildStoragePayload({...input,accessKey:'',secretKey:''},existing,true)).not.toHaveProperty('verifyCleanupAccess'))
  it('sends cleanup verification only for an explicit credential rotation',()=>expect(buildStoragePayload(input,existing,true)).toMatchObject({accessKey:'AKIA',secretKey:'secret',verifyCleanupAccess:true}))
})
