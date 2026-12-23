import request from '@/utils/request'
import type { ApiData, AwsFolder } from '@/types/aws'

const base = '/api/aws/folders'
export const listFolders = (projectId: number, parentId?: number, signal?: AbortSignal) => request<ApiData<AwsFolder[]>>({ url: `${base}/tree`, method: 'get', params: { projectId, parentId }, signal })
export const getFolderStoragePath = (projectId: number, folderId: number, signal?: AbortSignal) => request<ApiData<string>>({ url: `${base}/${folderId}/storage-path`, method: 'get', params: { projectId }, signal })
export const createFolder = (data: { projectId: number; parentId: number; folderName: string }, signal?: AbortSignal, silent?: boolean) => request<ApiData<AwsFolder>>({ url: base, method: 'post', data, signal, silent })
export const renameFolder = (id: number, folderName: string) => request<ApiData<AwsFolder>>({ url: `${base}/${id}`, method: 'put', data: { folderName } })
export const moveFolder = (id: number, targetFolderId: number) => request<ApiData<AwsFolder>>({ url: `${base}/${id}/move`, method: 'post', data: { targetFolderId } })
export const recycleFolder = (id: number, idempotencyKey: string, permanent = false) => request<void>({ url: `${base}/${id}`, method: 'delete', params: { permanent }, headers: { 'Idempotency-Key': idempotencyKey } })
export const restoreFolder = (id: number, data: { recycleBatchId: number; parentId: number; folderName?: string }) => request<ApiData<AwsFolder>>({ url: `${base}/${id}`, method: 'put', data: { ...data, restore: true } })
