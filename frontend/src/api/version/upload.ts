import request, { type DataResponse } from '@/utils/request'
import type { FileStatus, UploadProgress } from '@/types/aws'

export interface UploadResult {
  objectKey: string
  url: string | null
  size: number
  md5: string
  fileId: number
  projectId: number
  status: FileStatus
  sha256: string
  progress?: UploadProgress
}

export interface UploadContext { projectId?: number; folderId?: number; merchantNo?: string; retryFileId?: number; replaceFileId?: number }

function upload(file: File, kind: 'package' | 'hot', context: UploadContext, key: string, signal?: AbortSignal): Promise<DataResponse<UploadResult>> {
  const formData = new FormData()
  formData.append('file', file)
  for (const [name, value] of Object.entries(context)) if (value !== undefined) formData.append(name, String(value))
  return request<DataResponse<UploadResult>>({
    url: `/version/upload/${kind}`,
    method: 'post',
    timeout: 600000,
    signal,
    data: formData,
    headers: { 'Content-Type': 'multipart/form-data', 'Idempotency-Key': key }
  })
}

export const uploadPackage = (file: File, context: UploadContext = {}, key: string = crypto.randomUUID(), signal?: AbortSignal) => upload(file, 'package', context, key, signal)
export const uploadHot = (file: File, context: UploadContext = {}, key: string = crypto.randomUUID(), signal?: AbortSignal) => upload(file, 'hot', context, key, signal)
export const getUploadStatus = (fileId: number, signal?: AbortSignal) => request<DataResponse<UploadResult>>({url:`/version/upload/files/${fileId}`,method:'get',signal,silent:true})
