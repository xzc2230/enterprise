import request from '@/utils/request'
import type { AxiosPromise } from 'axios'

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

export function listConfig(query: VersionConfigQuery): AxiosPromise {
  return request({
    url: '/version/config/list',
    method: 'get',
    params: query
  })
}

export function getConfig(id: number): AxiosPromise {
  return request({
    url: '/version/config/' + id,
    method: 'get'
  })
}

export function addConfig(data: VersionConfig): AxiosPromise {
  return request({
    url: '/version/config',
    method: 'post',
    data
  })
}

export function updateConfig(data: VersionConfig): AxiosPromise {
  return request({
    url: '/version/config',
    method: 'put',
    data
  })
}

export function publishConfig(id: number): AxiosPromise {
  return request({
    url: '/version/config/' + id + '/publish',
    method: 'put'
  })
}

export function copyConfig(id: number): AxiosPromise {
  return request({
    url: '/version/config/' + id + '/copy',
    method: 'post'
  })
}

export function delConfig(ids: number | number[]): AxiosPromise {
  return request({
    url: '/version/config/' + ids,
    method: 'delete'
  })
}
