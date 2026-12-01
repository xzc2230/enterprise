/* @vitest-environment jsdom */
import { describe, expect, it } from 'vitest'
import { publicErrorMessage } from './request'

describe('publicErrorMessage', () => {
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
