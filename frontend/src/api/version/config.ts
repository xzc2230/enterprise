import request, { type DataResponse, type TableResponse } from '@/utils/request'

export type ConfigType = 'package' | 'hot'
export type ConfigStatus = 'draft' | 'published' | 'offline'

export interface VersionConfig {
  id?: number
  merchantNo: string
  platform: string
  channel: string
  configType: ConfigType
  version: string
  minVersion?: string
  forceUpdate?: boolean
  downloadUrl?: string
  manifestUrl?: string
  fileMd5?: string
  fileSize?: number
  title?: string
  content?: string
  redirectToStore?: boolean
  status?: ConfigStatus
  publishTime?: string
}

export interface VersionConfigQuery {
  merchantNo?: string
  platform?: string
  channel?: string
  configType?: ConfigType
  status?: ConfigStatus
  pageNum: number
  pageSize: number
}

export function listConfig(query: VersionConfigQuery): Promise<TableResponse<VersionConfig>> {
  return request<TableResponse<VersionConfig>>({
    url: '/version/config/list',
    method: 'get',
    params: query
  })
}

export function getConfig(id: number): Promise<DataResponse<VersionConfig>> {
  return request<DataResponse<VersionConfig>>({
    url: '/version/config/' + id,
    method: 'get'
  })
}

export function addConfig(data: VersionConfig): Promise<DataResponse<unknown>> {
  return request<DataResponse<unknown>>({
    url: '/version/config',
    method: 'post',
    data
  })
}

export function updateConfig(data: VersionConfig): Promise<DataResponse<unknown>> {
  return request<DataResponse<unknown>>({
    url: '/version/config',
    method: 'put',
    data
  })
}

export function publishConfig(id: number): Promise<DataResponse<unknown>> {
  return request<DataResponse<unknown>>({
    url: '/version/config/' + id + '/publish',
    method: 'put'
  })
}

export function copyConfig(id: number): Promise<DataResponse<number>> {
  return request<DataResponse<number>>({
    url: '/version/config/' + id + '/copy',
    method: 'post'
  })
}

export function delConfig(ids: number | number[]): Promise<DataResponse<unknown>> {
  return request<DataResponse<unknown>>({
    url: '/version/config/' + ids,
    method: 'delete'
  })
}
