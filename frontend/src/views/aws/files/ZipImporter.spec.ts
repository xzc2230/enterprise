// @vitest-environment jsdom
import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import { describe, expect, it, vi } from 'vitest'
import ZipImporter from './components/ZipImporter.vue'
import { completeZipImport, listZipImports, retryZipImport, signZipPart, startZipImport, type ZipImport } from '@/api/aws/zipImport'

vi.mock('@/api/aws/zipImport', () => ({
  listZipImports: vi.fn(),
  retryZipImport: vi.fn(),
  signZipPart: vi.fn(),
  startZipImport: vi.fn(),
  completeZipImport: vi.fn()
}))

describe('ZIP import task list', () => {
  it('continues the existing session, skips uploaded parts and only renews the expired URL', async () => {
    const existing: ZipImport = {
      id: 'resume-id', parentId: 42, version: '1.4.0', status: 'UPLOADING', fileCount: 0,
      directoryCount: 0, completedCount: 0, retryable: false, canUpload: true, partSizeBytes: 4
    }
    const valid = new Date(Date.now() + 60_000).toISOString()
    vi.mocked(listZipImports).mockResolvedValue({ data: [existing] })
    vi.mocked(startZipImport).mockResolvedValue({ data: {
      ...existing,
      uploadParts: [1, 2, 3].map(partNumber => ({
        partNumber, url: `https://upload.test/${partNumber}`,
        expiresAt: partNumber === 3 ? new Date(0).toISOString() : valid
      })),
      uploadedParts: [{ partNumber: 1, etag: 'saved-1' }]
    } })
    vi.mocked(signZipPart).mockResolvedValue({ data: { url: 'https://upload.test/renewed-3', expiresAt: valid } })
    vi.mocked(completeZipImport).mockResolvedValue({ data: { ...existing, status: 'QUEUED' } })
    let networkFailure = true
    const fetchPart = vi.fn(async (url: string) => {
      if (url.endsWith('/2') && networkFailure) {
        networkFailure = false
        throw new TypeError('network failure')
      }
      return new Response('', { headers: { ETag: url.endsWith('/2') ? 'uploaded-2' : 'uploaded-3' } })
    })
    vi.stubGlobal('fetch', fetchPart)
    const host = document.createElement('div')
    document.body.append(host)
    const app = createApp(ZipImporter, {
      active: true, projectId: 3, parentId: 42, targetLabel: 'Test', resumeZipId: existing.id
    })
    app.use(ElementPlus)
    app.directive('hasPermi', {})
    app.mount(host)
    try {
      await vi.waitFor(() => expect(host.textContent).toContain('继续上传'))
      const input = host.querySelector<HTMLInputElement>('input[type=file]')!
      const bytes = Uint8Array.from([1, 2, 3, 4, 5, 6, 7, 8, 9, 10])
      Object.defineProperty(input, 'files', { value: [{ name: 'archive.zip', size: bytes.length,
        slice: (first: number, last: number) => ({ arrayBuffer: async () => bytes.slice(first, last).buffer })
      }] })
      input.dispatchEvent(new Event('change', { bubbles: true }))
      host.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }))
      await vi.waitFor(() => expect(completeZipImport).toHaveBeenCalledWith('resume-id', expect.any(String), [
        { partNumber: 1, etag: 'saved-1' }, { partNumber: 2, etag: 'uploaded-2' }, { partNumber: 3, etag: 'uploaded-3' }
      ]))
      expect(startZipImport).toHaveBeenCalledWith(expect.objectContaining({ id: 'resume-id' }))
      expect(signZipPart).toHaveBeenCalledTimes(1)
      expect(signZipPart).toHaveBeenCalledWith('resume-id', 3, expect.any(AbortSignal))
      expect(fetchPart.mock.calls.map(([url]) => url).sort()).toEqual([
        'https://upload.test/2', 'https://upload.test/2', 'https://upload.test/renewed-3'
      ])
      expect(completeZipImport).toHaveBeenCalledTimes(1)
    } finally {
      app.unmount()
      host.remove()
      vi.unstubAllGlobals()
    }
  })

  it('retries a saved job and only offers the manifest after the batch succeeds', async () => {
    const failed: ZipImport = {
      id: 'import-id', parentId: 42, version: '1.4.0', status: 'FAILED', fileCount: 2,
      directoryCount: 1, completedCount: 1, retryable: true, canUpload: false, partSizeBytes: 16 * 1024 * 1024
    }
    const queued: ZipImport = { ...failed, status: 'QUEUED', retryable: false }
    const done: ZipImport = { ...queued, status: 'SUCCEEDED', completedCount: 2, folderId: 100, manifestFileId: 101 }
    vi.mocked(listZipImports).mockResolvedValueOnce({ data: [failed] })
      .mockResolvedValueOnce({ data: [queued] }).mockResolvedValue({ data: [done] })
    vi.mocked(retryZipImport).mockResolvedValue({ data: queued })
    const completed = vi.fn()
    const host = document.createElement('div')
    document.body.append(host)
    const app = createApp(ZipImporter, { active: true, projectId: 3, parentId: 42, targetLabel: 'Test', onCompleted: completed })
    app.use(ElementPlus)
    app.directive('hasPermi', {})
    app.mount(host)
    const button = (label: string) => [...host.querySelectorAll('button')].find(node => node.textContent?.trim() === label)
    try {
      await vi.waitFor(() => expect(button('重试后台处理')).toBeDefined())
      expect(button('下载热更新 JSON')).toBeUndefined()
      button('重试后台处理')?.click()
      await vi.waitFor(() => expect(host.textContent).toContain('等待后台处理'))
      expect(retryZipImport).toHaveBeenCalledWith('import-id')
      expect(button('下载热更新 JSON')).toBeUndefined()
      button('刷新')?.click()
      await vi.waitFor(() => expect(button('下载热更新 JSON')).toBeDefined())
      expect(button('打开版本目录')).toBeDefined()
      expect(completed).toHaveBeenCalledTimes(1)
    } finally {
      app.unmount()
      host.remove()
    }
  })
})
