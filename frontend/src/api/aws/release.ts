import request, { type DataResponse, type TableResponse } from '@/utils/request'
import type { ApiData, AwsRelease, AwsReleaseInput, PageData, PageQuery } from '@/types/aws'

const base = '/version/config'
export interface ReleaseQuery extends PageQuery { projectId: number; platform?: string; channel?: string }
type LegacyRelease = Omit<AwsRelease, 'status'> & { status: Lowercase<AwsRelease['status']> | AwsRelease['status']; configType?: AwsReleaseInput['releaseType']; releaseId?: number }
function normalize(value: LegacyRelease): AwsRelease {
  return { ...value, releaseType: value.releaseType ?? value.configType!, status: value.status.toUpperCase() as AwsRelease['status'] }
}
async function result(config: Parameters<typeof request>[0]): Promise<ApiData<AwsRelease>> {
  const response = await request<DataResponse<LegacyRelease>>(config)
  return { data: normalize(response.data) }
}
export async function listReleases(params: ReleaseQuery, signal?: AbortSignal): Promise<ApiData<PageData<AwsRelease>>> {
  const { page, ...query } = params
  const response = await request<TableResponse<LegacyRelease>>({ url: `${base}/list`, method: 'get', params: { ...query, pageNum: page ?? 1 }, signal })
  return { data: { items: response.rows.map(normalize), total: response.total } }
}
export const getRelease = (id: number, signal?: AbortSignal) => result({ url: `${base}/${id}`, method: 'get', signal })
export const createRelease = (data: AwsReleaseInput, signal?: AbortSignal) => result({ url: base, method: 'post', data: { ...data, configType: data.releaseType }, signal })
export const updateRelease = (id: number, data: AwsReleaseInput, signal?: AbortSignal) => result({ url: base, method: 'put', data: { ...data, id, configType: data.releaseType }, signal })
export const publishRelease = (id: number, signal?: AbortSignal) => result({ url: `${base}/${id}/publish`, method: 'put', signal })
export const offlineRelease = (id: number, signal?: AbortSignal) => result({ url: `${base}/${id}/offline`, method: 'post', signal })
export async function copyRelease(id: number, signal?: AbortSignal): Promise<ApiData<AwsRelease>> {
  const response = await request<DataResponse<number>>({ url: `${base}/${id}/copy`, method: 'post', signal })
  return getRelease(response.data, signal)
}
export const deleteRelease = (id: number, signal?: AbortSignal) => request({ url: `${base}/${id}`, method: 'delete', signal })
