import { beforeEach, describe, expect, it, vi } from 'vitest'
import request from '@/utils/request'
import { listReleases, getRelease, createRelease, updateRelease, publishRelease, offlineRelease, copyRelease } from './release'
import { initiateUpload, signUploadPart, completeUpload, abortUpload, abortUploadForFile } from './upload'
import type { AwsReleaseInput } from '@/types/aws'
import { uploadPackage } from '@/api/version/upload'

vi.mock('@/utils/request', () => ({ default: vi.fn() }))
const input: AwsReleaseInput = { projectId: 2, platform: 'android', channel: 'compat-test', releaseType: 'package', version: '1.0', minVersion: '0.9', forceUpdate: false, redirectToStore: false, files: [{ fileId: 44, fileRole: 'PACKAGE', sortOrder: 0, requiredFlag: true }] }
const legacy = { ...input, id: 108, releaseId: 42, releaseNo: 'release', configType: 'package', status: 'draft' }

beforeEach(() => vi.mocked(request).mockReset())

describe('legacy version configuration routes', () => {
  it('converts old list envelope and pagination while retaining project scope', async () => {
    vi.mocked(request).mockResolvedValue({ code: 200, rows: [legacy], total: 1 })
    const controller = new AbortController()
    const result = await listReleases({ projectId: 2, page: 3, pageSize: 10, platform: 'android' }, controller.signal)
    expect(request).toHaveBeenCalledWith(expect.objectContaining({ url: '/version/config/list', method: 'get', signal: controller.signal, params: expect.objectContaining({ projectId: 2, pageNum: 3, pageSize: 10 }) }))
    expect(result.data).toEqual({ items: [expect.objectContaining({ id: 108, status: 'DRAFT', releaseType: 'package', files: input.files })], total: 1 })
  })

  it('reads using the legacy API id rather than the internal release id', async () => {
    vi.mocked(request).mockResolvedValue({ code: 200, data: legacy })
    expect((await getRelease(108)).data.status).toBe('DRAFT')
    expect(request).toHaveBeenCalledWith(expect.objectContaining({ url: '/version/config/108', method: 'get' }))
  })

  it('uses original create/edit paths and configType field without dropping file links', async () => {
    vi.mocked(request).mockResolvedValue({ code: 200, data: legacy })
    expect((await createRelease(input)).data.id).toBe(108)
    expect(request).toHaveBeenLastCalledWith(expect.objectContaining({ url: '/version/config', method: 'post', data: expect.objectContaining({ configType: 'package', projectId: 2, files: input.files }) }))
    await updateRelease(108, input)
    expect(request).toHaveBeenLastCalledWith(expect.objectContaining({ url: '/version/config', method: 'put', data: expect.objectContaining({ id: 108, configType: 'package' }) }))
  })

  it('uses old publish method and normalizes transition results', async () => {
    vi.mocked(request).mockResolvedValueOnce({ code: 200, data: { ...legacy, status: 'published' } }).mockResolvedValueOnce({ code: 200, data: { ...legacy, status: 'offline' } })
    expect((await publishRelease(108)).data.status).toBe('PUBLISHED')
    expect(request).toHaveBeenLastCalledWith(expect.objectContaining({ url: '/version/config/108/publish', method: 'put' }))
    expect((await offlineRelease(108)).data.status).toBe('OFFLINE')
    expect(request).toHaveBeenLastCalledWith(expect.objectContaining({ url: '/version/config/108/offline', method: 'post' }))
  })

  it('loads the copied draft from the numeric copy result', async () => {
    vi.mocked(request).mockResolvedValueOnce({ code: 200, data: 109 }).mockResolvedValueOnce({ code: 200, data: { ...legacy, id: 109 } })
    const controller = new AbortController()
    expect((await copyRelease(108, controller.signal)).data.id).toBe(109)
    expect(request).toHaveBeenNthCalledWith(1, expect.objectContaining({ url: '/version/config/108/copy', method: 'post' }))
    expect(request).toHaveBeenNthCalledWith(2, expect.objectContaining({ url: '/version/config/109', signal: controller.signal }))
  })
})

describe('legacy upload routes', () => {
  it('passes project and retry context to the original multipart endpoint', async () => {
    vi.mocked(request).mockResolvedValue({code:200,data:{}})
    const file=new File(['zip'],'bundle.zip',{type:'application/x-zip-compressed'})
    await uploadPackage(file,{projectId:2,folderId:5,retryFileId:40},'multipart-key')
    const options=vi.mocked(request).mock.calls[0][0]
    expect(options.url).toBe('/version/upload/package')
    const form=options.data as FormData
    expect(form.get('projectId')).toBe('2')
    expect(form.get('folderId')).toBe('5')
    expect(form.get('retryFileId')).toBe('40')
    expect(options.headers).toEqual(expect.objectContaining({'Idempotency-Key':'multipart-key'}))
  })
  it('retains direct S3 upload lifecycle, retry/replacement and idempotency', async () => {
    vi.mocked(request).mockResolvedValue({ data: {} })
    const body = { projectId: 2, folderId: 5, displayName: 'image.png', contentType: 'image/png', sizeBytes: 100, sha256: 'a'.repeat(64), retryFileId: 40 }
    await initiateUpload(body, 'init-key')
    expect(request).toHaveBeenLastCalledWith(expect.objectContaining({ url: '/version/upload/initiate', data: body, headers: { 'Idempotency-Key': 'init-key' } }))
    await signUploadPart(9, 1, [])
    expect(request).toHaveBeenLastCalledWith(expect.objectContaining({ url: '/version/upload/9/parts/sign', data: { partNumber: 1, results: [] } }))
    const complete = { sha256: body.sha256, parts: [{ partNumber: 1, etag: 'etag' }], results: [] }
    await completeUpload(9, complete, 'confirm-key')
    expect(request).toHaveBeenLastCalledWith(expect.objectContaining({ url: '/version/upload/9/complete', timeout: 60000, data: complete, headers: { 'Idempotency-Key': 'confirm-key' } }))
    await abortUpload(9, [], 'abort-key')
    expect(request).toHaveBeenLastCalledWith(expect.objectContaining({ url: '/version/upload/9/abort' }))
    await abortUploadForFile(44, 'abort-file-key')
    expect(request).toHaveBeenLastCalledWith(expect.objectContaining({ url: '/version/upload/files/44/abort' }))
  })
})
