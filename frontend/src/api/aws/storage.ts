import request from '@/utils/request'
import type { ApiData, AwsStorageConfig, PageData, PageQuery, StorageConfigInput } from '@/types/aws'

const base = '/api/aws/storage-configs'

export const listStorageConfigs = (params: PageQuery = {}) => request<ApiData<PageData<AwsStorageConfig>>>({ url: base, method: 'get', params })
export const getStorageConfig = (id: number) => request<ApiData<AwsStorageConfig>>({ url: `${base}/${id}`, method: 'get' })
export const createStorageConfig = (data: StorageConfigInput) => request<ApiData<AwsStorageConfig>>({ url: base, method: 'post', data })
export const updateStorageConfig = (id: number, data: StorageConfigInput) => request<ApiData<AwsStorageConfig>>({ url: `${base}/${id}`, method: 'put', data })
export const removeStorageConfig = (id: number) => request<void>({ url: `${base}/${id}`, method: 'delete' })
export const testStorageConfig = (id: number) => request<ApiData<{ success: boolean; testedAt: string; message: string }>>({ url: `${base}/${id}/test`, method: 'post' })
