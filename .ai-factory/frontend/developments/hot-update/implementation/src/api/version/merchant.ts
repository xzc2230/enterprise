import request from '@/utils/request'
import type { AxiosPromise } from 'axios'

export interface VersionMerchant {
  id?: number
  merchantNo: string
  versionApiPath: string
  apiBaseUrl?: string
  fullApiUrl?: string
  status: number
  remark?: string
}

export interface VersionMerchantQuery {
  merchantNo?: string
  status?: number
  pageNum: number
  pageSize: number
}

export function listMerchant(query: VersionMerchantQuery): AxiosPromise {
  return request({
    url: '/version/merchant/list',
    method: 'get',
    params: query
  })
}

export function getMerchant(id: number): AxiosPromise {
  return request({
    url: '/version/merchant/' + id,
    method: 'get'
  })
}

export function addMerchant(data: VersionMerchant): AxiosPromise {
  return request({
    url: '/version/merchant',
    method: 'post',
    data
  })
}

export function updateMerchant(data: VersionMerchant): AxiosPromise {
  return request({
    url: '/version/merchant',
    method: 'put',
    data
  })
}

export function delMerchant(ids: number | number[]): AxiosPromise {
  return request({
    url: '/version/merchant/' + ids,
    method: 'delete'
  })
}
