import request from '@/utils/request'
import type { ApiData, AwsProject, PageData, PageQuery, ProjectCreateInput, ProjectCurrencyInput, ProjectUpdateInput } from '@/types/aws'

const base = '/api/aws/projects'
export interface ProjectQuery extends PageQuery { merchantNo?: string }

export const listProjects = (params: ProjectQuery = {}) => request<ApiData<PageData<AwsProject>>>({ url: base, method: 'get', params })
export const getProject = (id: number) => request<ApiData<AwsProject>>({ url: `${base}/${id}`, method: 'get' })
export const createProject = (data: ProjectCreateInput) => request<ApiData<AwsProject>>({ url: base, method: 'post', data })
export const updateProject = (id: number, data: ProjectUpdateInput) => request<ApiData<AwsProject>>({ url: `${base}/${id}`, method: 'put', data })
export const updateProjectCurrency = (id: number, data: ProjectCurrencyInput) => request<ApiData<AwsProject>>({ url: `${base}/${id}`, method: 'put', data })
export const removeProject = (id: number) => request<void>({ url: `${base}/${id}`, method: 'delete' })
