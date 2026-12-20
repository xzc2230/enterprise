import request from '@/utils/request'
import type { ApiData, AwsFileDetail, AwsFileObject, AwsFolder, AwsProject, PageData, PageQuery } from '@/types/aws'
import type { FileQuery } from '@/api/aws/file'

const base = '/version/config'
export const listReleaseProjects = (params: PageQuery, signal?: AbortSignal) => request<ApiData<PageData<AwsProject>>>({ url: `${base}/projects`, method: 'get', params, signal })
export const listReleaseFolders = (projectId: number, parentId?: number, signal?: AbortSignal) => request<ApiData<AwsFolder[]>>({ url: `${base}/folders`, method: 'get', params: { projectId, parentId }, signal })
export const listReleaseFiles = (params: FileQuery, signal?: AbortSignal) => request<ApiData<PageData<AwsFileObject>>>({ url: `${base}/files`, method: 'get', params, signal })
export const getReleaseFile = (id: number, signal?: AbortSignal, silent = false) => request<ApiData<AwsFileDetail>>({ url: `${base}/files/${id}`, method: 'get', signal, silent })
