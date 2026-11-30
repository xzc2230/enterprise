import request, { type DataResponse, type TableResponse } from '@/utils/request'

export interface VersionMerchant {
  id?: number
  merchantNo: string
  versionApiPath: string
  apiBaseUrl?: string
  fullApiUrl?: string
  status: number
  remark?: string
  updateTime?: string
}

export interface VersionMerchantQuery {
  merchantNo?: string
  status?: number
  pageNum: number
  pageSize: number
}

export function listMerchant(query: VersionMerchantQuery): Promise<TableResponse<VersionMerchant>> {
  return request<TableResponse<VersionMerchant>>({
    url: '/version/merchant/list',
    method: 'get',
    params: query
  })
}

export function getMerchant(id: number): Promise<DataResponse<VersionMerchant>> {
  return request<DataResponse<VersionMerchant>>({
    url: '/version/merchant/' + id,
    method: 'get'
  })
}

export function addMerchant(data: VersionMerchant): Promise<DataResponse<unknown>> {
  return request<DataResponse<unknown>>({
    url: '/version/merchant',
    method: 'post',
    data
  })
}

export function updateMerchant(data: VersionMerchant): Promise<DataResponse<unknown>> {
  return request<DataResponse<unknown>>({
    url: '/version/merchant',
    method: 'put',
    data
  })
}

export function delMerchant(ids: number | number[]): Promise<DataResponse<unknown>> {
  return request<DataResponse<unknown>>({
    url: '/version/merchant/' + ids,
    method: 'delete'
  })
}
