import request, { type DataResponse } from '@/utils/request'

export interface UploadResult {
  objectKey: string
  url: string
  size: number
  md5: string
}

export function uploadPackage(file: File): Promise<DataResponse<UploadResult>> {
  const formData = new FormData()
  formData.append('file', file)
  return request<DataResponse<UploadResult>>({
    url: '/version/upload/package',
    method: 'post',
    data: formData,
    headers: { 'Content-Type': 'multipart/form-data' }
  })
}

export function uploadHot(file: File): Promise<DataResponse<UploadResult>> {
  const formData = new FormData()
  formData.append('file', file)
  return request<DataResponse<UploadResult>>({
    url: '/version/upload/hot',
    method: 'post',
    data: formData,
    headers: { 'Content-Type': 'multipart/form-data' }
  })
}
