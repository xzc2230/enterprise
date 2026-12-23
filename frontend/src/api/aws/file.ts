import request from '@/utils/request'
import type { ApiData, AwsFileDetail, AwsFileObject, FileStatus, PageData, PageQuery, RecycleEntry } from '@/types/aws'

const base = '/api/aws'
export interface FileQuery extends PageQuery { projectId: number; folderId?: number; search?: string; status?: FileStatus }
export const listFiles = (params: FileQuery, signal?: AbortSignal) => request<ApiData<PageData<AwsFileObject>>>({ url: `${base}/files`, method: 'get', params, signal })
interface DownloadLocation {
  displayName: string
  bucket: string
  key: string
  versionId?: string | null
}
export const listDownloadLocations = (params: { projectId: number; folderId: number; afterId: number }, signal: AbortSignal) =>
  request<ApiData<{ items: DownloadLocation[]; nextAfterId?: number | null }>>({ url: `${base}/files/download-locations`, method: 'get', params, signal })
export const listRecycleBin = (params: PageQuery & { projectId: number }, signal?: AbortSignal) => request<ApiData<PageData<RecycleEntry>>>({ url: `${base}/recycle-bin`, method: 'get', params, signal })
export const getFile = (id: number, signal?: AbortSignal, silent = false) => request<ApiData<AwsFileDetail>>({ url: `${base}/files/${id}`, method: 'get', signal, silent })
export const renameFile = (id: number, displayName: string) => request<ApiData<AwsFileObject>>({ url: `${base}/files/${id}/rename`, method: 'put', data: { displayName } })
export const dismissFailedFile = (id: number) => request<void>({ url: `${base}/files/${id}/failed-record`, method: 'delete' })
export const moveFile = (id: number, targetFolderId: number) => request<ApiData<AwsFileObject>>({ url: `${base}/files/${id}/move`, method: 'post', data: { targetFolderId } })
export const recycleFile = (id: number, idempotencyKey: string, permanent = false) => request<void>({ url: `${base}/files/${id}`, method: 'delete', params: { permanent }, headers: { 'Idempotency-Key': idempotencyKey } })
export const restoreFile = (id: number, data: { recycleBatchId: number; targetFolderId: number; displayName?: string }) => request<ApiData<AwsFileObject>>({ url: `${base}/files/${id}/restore`, method: 'post', data })
