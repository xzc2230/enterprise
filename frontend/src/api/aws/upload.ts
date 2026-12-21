import request from '@/utils/request'
import type { ApiData, AwsFileObject, SignedPart, UploadInitiated, UploadObservation } from '@/types/aws'

const base = '/version/upload'
export interface InitiateUpload { projectId: number; folderId: number; displayName: string; contentType: string; sizeBytes: number; sha256: string; md5?: string; replaceFileId?: number; retryFileId?: number; directoryUpload?: boolean }
export const initiateUpload = (data: InitiateUpload, key: string) => request<ApiData<UploadInitiated>>({ url: `${base}/initiate`, method: 'post', data, headers: { 'Idempotency-Key': key } })
export const signUploadPart = (id: number | string, partNumber: number, results: UploadObservation[]) => request<ApiData<SignedPart>>({ url: `${base}/${id}/parts/sign`, method: 'post', data: { partNumber, results } })
export const completeUpload = (id: number | string, data: { sha256: string; parts: { partNumber: number; etag: string }[]; results: UploadObservation[] }, key: string) => request<ApiData<AwsFileObject>>({ url: `${base}/${id}/complete`, timeout: 60000, method: 'post', data, headers: { 'Idempotency-Key': key } })
export const abortUpload = (id: number | string, results: UploadObservation[], key: string) => request<void>({ url: `${base}/${id}/abort`, method: 'post', data: { results }, headers: { 'Idempotency-Key': key } })
export const abortUploadForFile = (fileId: number, key: string) => request<void>({ url: `${base}/files/${fileId}/abort`, method: 'post', headers: { 'Idempotency-Key': key } })
