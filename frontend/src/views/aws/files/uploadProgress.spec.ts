import { afterEach, describe, expect, it, vi } from 'vitest'
import type { AwsFileObject } from '@/types/aws'
import { canAbortTransfer, uploadProgressText, uploadStatusText } from './uploadProgress'
const file={id:1,projectId:1,folderId:1,displayName:'file',contentType:'application/octet-stream',sizeBytes:1,status:'UPLOADING'} as AwsFileObject

describe('upload progress presentation',()=>{
  afterEach(()=>vi.useRealTimers())
  it('retains legacy transfer controls while hiding them after confirmation starts',()=>{
    expect(uploadStatusText(file)).toBe('上传中');expect(canAbortTransfer(file)).toBe(true)
    for(const phase of ['CONFIRMING','VERIFYING','ABORTING'] as const) expect(canAbortTransfer({...file,uploadProgress:{phase}})).toBe(false)
  })
  it('uses the persisted verification clock to show slow guidance without reporting failure',()=>{
    vi.useFakeTimers();vi.setSystemTime(new Date('2026-12-03T10:02:00Z'))
    const message=uploadProgressText({...file,uploadProgress:{phase:'VERIFYING',verificationStartedAt:'2026-12-03T10:00:00Z',elapsedSeconds:5,method:'S3_BATCH'}})
    expect(message).toContain('120 秒');expect(message).toContain('校验耗时较长');expect(message).not.toContain('失败')
  })
  it('does not print error identifiers or job contents from progress metadata',()=>{
    const message=uploadProgressText({...file,uploadProgress:{phase:'VERIFYING',startedAt:'invalid',errorCode:'PRIVATE_PROVIDER_ERROR',jobId:'private-job'}})
    expect(message).toContain('联系管理员');expect(message).not.toContain('PRIVATE_PROVIDER_ERROR');expect(message).not.toContain('private-job');expect(message).not.toContain('NaN')
  })
  it('does not call a slow transfer or legacy unknown progress a slow verification',()=>{
    const transferring=uploadProgressText({...file,uploadProgress:{phase:'UPLOADING',elapsedSeconds:120}})
    expect(transferring).toContain('上传耗时较长');expect(transferring).toContain('网络');expect(transferring).not.toContain('校验耗时较长')
    const legacy=uploadProgressText(file,120)
    expect(legacy).not.toContain('校验耗时较长');expect(legacy).toContain('进度')
    const aborting=uploadProgressText({...file,uploadProgress:{phase:'ABORTING',elapsedSeconds:120}})
    expect(aborting).not.toContain('校验耗时较长')
  })

  it('summarizes completed verification without repeating the availability label or aging its duration',()=>{
    const completed={...file,status:'AVAILABLE' as const,uploadProgress:{phase:'AVAILABLE' as const,method:'STREAM_SHA256' as const,verificationStartedAt:'2026-12-03T10:00:00.000Z',updatedAt:'2026-12-03T10:00:00.400Z',elapsedSeconds:7}}
    expect(uploadProgressText(completed)).toBe('流式 SHA-256 · 校验耗时不足1秒')
    expect(uploadProgressText({...completed,uploadProgress:{phase:'AVAILABLE',method:'S3_BATCH',elapsedSeconds:9}})).toBe('Batch 校验 · 总耗时9秒')
    expect(uploadProgressText({...completed,uploadProgress:{phase:'AVAILABLE',method:'S3_NATIVE'}})).toBe('S3 原生摘要 · 校验通过')
    expect(uploadProgressText({...file,status:'RECYCLED'})).toBe('已回收')
    expect(uploadProgressText({...file,status:'FAILED'})).toContain('重新上传')
  })

  it('shows stream percentage and elapsed time for large files',()=>{
    const message=uploadProgressText({...file,sizeBytes:20_000_000,uploadProgress:{phase:'VERIFYING',method:'STREAM_SHA256',verifiedBytes:10_000_000,totalBytes:20_000_000,elapsedSeconds:12}})
    expect(message).toContain('流式 SHA-256 · 50%');expect(message).toContain('12 秒');expect(message).not.toContain('批量')
  })
  it('omits invalid, mismatched and non-verification percentages',()=>{
    for(const [verifiedBytes,totalBytes] of [[-1,20],[21,20],[1.5,20],[1,0],[NaN,20],[1,Infinity],[1,19],[Number.MAX_SAFE_INTEGER+1,20]]) {
      expect(uploadProgressText({...file,sizeBytes:20,uploadProgress:{phase:'VERIFYING',method:'STREAM_SHA256',verifiedBytes,totalBytes}})).not.toContain('%')
    }
    for(const phase of ['UPLOADING','CONFIRMING','ABORTING'] as const) expect(uploadProgressText({...file,sizeBytes:20,uploadProgress:{phase,method:'STREAM_SHA256',verifiedBytes:10,totalBytes:20}})).not.toContain('%')
    expect(uploadProgressText({...file,sizeBytes:20,uploadProgress:{phase:'VERIFYING',method:'S3_BATCH',verifiedBytes:10,totalBytes:20}})).not.toContain('%')
  })
  it('shows zero and complete stream bytes while waiting for publication',()=>{
    for(const verifiedBytes of [0,20]) expect(uploadProgressText({...file,sizeBytes:20,uploadProgress:{phase:'VERIFYING',method:'STREAM_SHA256',verifiedBytes,totalBytes:20}})).toContain(`${verifiedBytes*5}%`)
  })

})
