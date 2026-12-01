import request from '@/utils/request'
import type { ApiData, AwsRelease, AwsReleaseInput, PageData, PageQuery } from '@/types/aws'

const base = '/api/aws/releases'
export interface ReleaseQuery extends PageQuery { projectId: number; platform?: string; channel?: string }
export const listReleases = (params: ReleaseQuery, signal?: AbortSignal) => request<ApiData<PageData<AwsRelease>>>({ url: base, method: 'get', params, signal })
export const getRelease = (id: number, signal?: AbortSignal) => request<ApiData<AwsRelease>>({ url: `${base}/${id}`, method: 'get', signal })
export const createRelease = (data: AwsReleaseInput, signal?: AbortSignal) => request<ApiData<AwsRelease>>({ url: base, method: 'post', data, signal })
export const updateRelease = (id: number, data: AwsReleaseInput, signal?: AbortSignal) => request<ApiData<AwsRelease>>({ url: `${base}/${id}`, method: 'put', data, signal })
export const publishRelease = (id: number, signal?: AbortSignal) => request<ApiData<AwsRelease>>({ url: `${base}/${id}/publish`, method: 'post', signal })
export const offlineRelease = (id: number, signal?: AbortSignal) => request<ApiData<AwsRelease>>({ url: `${base}/${id}/offline`, method: 'post', signal })
export const copyRelease = (id: number, signal?: AbortSignal) => request<ApiData<AwsRelease>>({ url: `${base}/${id}/copy`, method: 'post', signal })
