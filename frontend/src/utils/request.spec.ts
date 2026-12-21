/* @vitest-environment jsdom */
import { describe, expect, it, vi } from 'vitest'
import { AxiosError } from 'axios'
import { ElMessage } from 'element-plus'
import request, { publicErrorMessage, requestFailureDetails } from './request'

describe('publicErrorMessage', () => {
  it('explains legacy errors without exposing unapproved backend messages', () => {
    expect(publicErrorMessage({code:400,errorCode:'INVALID_ARGUMENT',message:'private',detail:{reason:'LEGACY_PROJECT_AMBIGUOUS'}},'fallback')).toContain('选择项目')
    expect(publicErrorMessage({code:400,errorCode:'INVALID_ARGUMENT',detail:{reason:'LEGACY_FILE_URL_REQUIRED'}},'fallback')).toContain('文件中心')
    expect(publicErrorMessage({code:400,errorCode:'invented',message:'private'},'fallback')).toBe('fallback')
  })
  it('explains upload policy failures using approved reasons', () => {
    for (const [reason, text] of Object.entries({UPLOAD_TYPE_NOT_ALLOWED:'文件类型',UPLOAD_SIZE_OUT_OF_RANGE:'文件大小',UPLOAD_INVALID_SHA256:'SHA-256',UPLOAD_INVALID_MD5:'MD5'})) {
      expect(publicErrorMessage({code:'INVALID_ARGUMENT',message:'private',detail:{reason}},'fallback')).toContain(text)
    }
    expect(publicErrorMessage({code:'INVALID_ARGUMENT',detail:{reason:'toString'}},'fallback')).toBe('请求参数有误，请检查后重试')
  })
  it('retains a safe request id and diagnostic metadata without provider messages',()=>{
    const detail=requestFailureDetails(new Error('safe',{cause:{response:{data:{requestId:'req-1',detail:{reason:'STORAGE_FORBIDDEN',steps:[{name:'项目校验',operation:'s3:DeleteObject',requiredActions:['s3:DeleteObjectVersion'],resource:'arn:aws:s3:::bucket/probe',awsRequestId:'aws-1',message:'secret'}]}}}}}))
    expect(detail.requestId).toBe('req-1');expect(detail.steps[0].requiredActions).toEqual(['s3:DeleteObjectVersion']);expect(JSON.stringify(detail)).not.toContain('secret')
  })
  it('explains pending verification without suggesting a blind refresh', () => {
    expect(publicErrorMessage({code:'CONFLICT',detail:{reason:'STORAGE_VERIFICATION_PENDING'}},'fallback'))
      .toContain('3 分钟');
  })
  it('distinguishes AWS cleanup denial from console permissions', () => {
    expect(publicErrorMessage({code:'CONFLICT',detail:{reason:'STORAGE_CLEANUP_FORBIDDEN'}},'fallback'))
      .toContain('历史探针');
    expect(publicErrorMessage({code:'CONFLICT',detail:{reason:'invented',message:'private'}},'fallback'))
      .toBe('当前状态已发生变化，请刷新后重试');
    expect(publicErrorMessage({code:'CONFLICT',detail:{reason:'toString'}},'fallback'))
      .toBe('当前状态已发生变化，请刷新后重试');
  })
  it('explains that a merchant already has an AWS project', () => {
    expect(publicErrorMessage({code:'CONFLICT',detail:{reason:'PROJECT_MERCHANT_EXISTS'}},'fallback'))
      .toBe('该商户号已关联 AWS 项目，请使用现有项目或选择其他商户号。')
  })
  it('maps only frontend-approved error codes to user-facing text', () => {
    expect(publicErrorMessage({ code: 'INVALID_ARGUMENT', message: 'internal details' }, 'fallback'))
      .toBe('请求参数有误，请检查后重试')
    expect(publicErrorMessage({ code: 'CONFLICT', message: 'row version=19' }, 'fallback'))
      .toBe('当前状态已发生变化，请刷新后重试')
  })

  it.each([
    'NoSuchKey: private-bucket/customer/root/file.zip',
    'AccessDenied for arn:aws:iam::123456789012:role/private',
    'at com.ruoyi.aws.storage.S3ObjectGateway.head(S3ObjectGateway.java:118)',
    'short server detail'
  ])('never passes through unapproved server text: %s', serverMessage => {
    expect(publicErrorMessage({ message: serverMessage }, '请求未能完成')).toBe('请求未能完成')
    expect(publicErrorMessage({ code: 'UNKNOWN', message: serverMessage }, '请求未能完成')).toBe('请求未能完成')
  })
})

it('keeps polling failures inline when silent is requested',async()=>{
  const message=vi.spyOn(ElMessage,'error').mockImplementation(()=>({close:()=>{}}) as any)
  try{await expect(request({url:'/poll',silent:true,adapter:async(config)=>{throw new AxiosError('offline','ERR_NETWORK',config)}})).rejects.toThrow('网络连接异常');expect(message).not.toHaveBeenCalled()}finally{message.mockRestore()}
})
