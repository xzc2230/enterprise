import request from '@/utils/request'
import type { ApiData } from '@/types/aws'

const base = '/api/aws/zip-imports'

export interface ZipImport {
  id: string
  parentId: number
  version: string
  status: 'UPLOADING' | 'QUEUED' | 'RUNNING' | 'RETRY' | 'FAILED' | 'SUCCEEDED' | 'EXPIRED'
  fileCount: number
  directoryCount: number
  completedCount: number
  error?: string
  retryable: boolean
  canUpload: boolean
  folderId?: number
  manifestFileId?: number
  partSizeBytes: number
}

export interface ZipPart { partNumber: number; etag: string }
export interface SignedZipPart { partNumber: number; url: string; expiresAt: string }

export const listZipImports = (projectId: number, parentId: number, signal: AbortSignal) =>
  request<ApiData<ZipImport[]>>({ url: base, params: { projectId, parentId }, signal, silent: true })

export const startZipImport = (data: {
  id: string; projectId: number; parentId: number; version: string; sizeBytes: number; sha256: string
}) => request<ApiData<ZipImport & { uploadParts?: SignedZipPart[]; uploadedParts?: ZipPart[] }>>({
  url: base, method: 'post', data, timeout: 60000
})

export const signZipPart = (id: string, part: number, signal: AbortSignal) =>
  request<ApiData<Omit<SignedZipPart, 'partNumber'>>>({ url: `${base}/${id}/parts/${part}`, method: 'post', signal, silent: true })

export const completeZipImport = (id: string, sha256: string, parts: ZipPart[]) =>
  request<ApiData<ZipImport>>({ url: `${base}/${id}/complete`, method: 'post', data: { sha256, parts }, timeout: 60000 })

export const retryZipImport = (id: string) =>
  request<ApiData<ZipImport>>({ url: `${base}/${id}/retry`, method: 'post' })
