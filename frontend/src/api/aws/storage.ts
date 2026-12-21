import request from '@/utils/request'
import type { ApiData, AwsStorageConfig, PageData, PageQuery, StorageConfigInput } from '@/types/aws'

const base = '/api/aws/storage-configs'

export const listStorageConfigs = (params: PageQuery = {}) => request<ApiData<PageData<AwsStorageConfig>>>({ url: base, method: 'get', params })
export const getStorageConfig = (id: number) => request<ApiData<AwsStorageConfig>>({ url: `${base}/${id}`, method: 'get' })
export interface StorageIdentityResult {success:boolean;accountId?:string;principalArn?:string;roleName:string;errorCode?:string}
export const getStorageIdentity = (id:number) => request<ApiData<StorageIdentityResult>>({url:`${base}/${id}/identity`,method:'get',timeout:60000})
export const createStorageConfig = (data: StorageConfigInput) => request<ApiData<AwsStorageConfig>>({ url: base, method: 'post', data })
export const updateStorageConfig = (id: number, data: StorageConfigInput) => request<ApiData<AwsStorageConfig>>({ url: `${base}/${id}`, method: 'put', data })
export const removeStorageConfig = (id: number) => request<void>({ url: `${base}/${id}`, method: 'delete' })
export interface StorageDeletionImpact { projects: number; folders: number; files: number; releases: number; bills: number }
export const getStorageDeletionImpact = (id: number) => request<ApiData<StorageDeletionImpact>>({ url: `${base}/${id}/deletion-impact`, method: 'get' })
export const testStorageConfig = (id: number) => request<ApiData<{ success: boolean; testedAt: string; message: string }>>({ url: `${base}/${id}/test`, method: 'post' })
export interface StorageDiagnosticStep {name:string;operation:string;requiredActions:string[];resource:string;status:'PASSED'|'FAILED'|'SKIPPED';errorCode?:string;awsRequestId?:string;guidance:string;elapsedMs:number}
export interface StorageDiagnosticsResult {success:boolean;testedAt:string;message:string;steps:StorageDiagnosticStep[];cleanupPending:boolean;readOnly:boolean}
export const diagnoseStorageConfig = (id:number) => request<ApiData<StorageDiagnosticsResult>>({url:`${base}/${id}/diagnostics`,method:'post',timeout:60000})
export const cleanupStorageProbe = (id: number) => request<ApiData<{ success: boolean; testedAt: string; message: string }>>({ url: `${base}/${id}/cleanup`, method: 'post', timeout:60000 })

export function validCredentialPair(input: StorageConfigInput, editing: AwsStorageConfig | undefined): boolean {
  const access = Boolean(input.accessKey?.trim()), secret = Boolean(input.secretKey?.trim())
  return editing ? access === secret : access && secret
}

export function buildStoragePayload(input: StorageConfigInput, editing: AwsStorageConfig | undefined, explicitlyVerifyCleanup: boolean): StorageConfigInput {
  if (!validCredentialPair(input, editing)) throw new Error(editing ? '访问密钥与密钥必须同时填写或同时留空' : '创建存储配置必须填写访问密钥与密钥')
  const payload = { ...input }
  if (!payload.accessKey) delete payload.accessKey
  if (!payload.secretKey) delete payload.secretKey
  delete payload.verifyCleanupAccess
  if (editing && payload.accessKey && payload.secretKey && explicitlyVerifyCleanup) payload.verifyCleanupAccess = true
  return payload
}

export function saveStorageConfig(editing: AwsStorageConfig | undefined, input: StorageConfigInput, explicitlyVerifyCleanup: boolean) {
  const payload = buildStoragePayload(input, editing, explicitlyVerifyCleanup)
  return editing ? updateStorageConfig(editing.id, payload) : createStorageConfig(payload)
}
