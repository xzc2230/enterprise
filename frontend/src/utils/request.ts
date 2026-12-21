import axios, { AxiosError, type AxiosRequestConfig, type AxiosResponse } from 'axios'
import { ElMessage } from 'element-plus'
import { clearAuthSession, readAuthSession } from './auth-session'

const service = axios.create({
  baseURL: import.meta.env.VITE_APP_BASE_API || '',
  timeout: 30000
})

let unauthorizedHandler: (() => void | Promise<void>) | undefined

export function setUnauthorizedHandler(handler: (() => void | Promise<void>) | undefined): void {
  unauthorizedHandler = handler
}

export async function handleUnauthorized(): Promise<void> {
  clearAuthSession()
  await unauthorizedHandler?.()
}

service.interceptors.request.use(config => {
  const token = readAuthSession()?.accessToken
  if (token) config.headers.set('Authorization', `Bearer ${token}`)
  return config
})

const PUBLIC_ERROR_CODES: Readonly<Record<string, string>> = {
  INVALID_ARGUMENT: '请求参数有误，请检查后重试',
  NOT_FOUND: '请求的内容不存在或已被移除',
  CONFLICT: '当前状态已发生变化，请刷新后重试',
  UPLOAD_FAILED: '文件校验失败，请重新上传',
  DEPENDENCY_UNAVAILABLE: '存储服务暂时不可用，请稍后重试',
  UNAUTHENTICATED: '登录状态已失效，请重新登录',
  FORBIDDEN: '没有权限执行此操作'
}
const STORAGE_REASONS: Readonly<Record<string,string>> = {
  STORAGE_DELETE_BUSY:'该配置的关联数据正在被迁移、上传、清理或其他操作使用，请等待操作结束后再删除。',
  STORAGE_DELETE_REFERENCED:'该配置仍被删除范围以外的数据库记录引用，未删除数据。请先核对其他项目的存储关联。',
  STORAGE_VERIFICATION_PENDING:'存储能力验证正在核对历史探针。安全核对窗口至少 3 分钟；窗口结束后使用相同项目参数再次保存。如仍未完成，请到存储配置查看待清理探针。',
  STORAGE_CLEANUP_FORBIDDEN:'AWS 拒绝历史探针清理。请检查报告中的具体操作、IAM 与桶策略；普通刷新不能解除权限限制。',
  STORAGE_FORBIDDEN:'AWS 拒绝项目存储能力验证。请核对下方失败操作及对应 IAM 权限、桶策略显式 Deny、权限边界和 SCP。',
  STORAGE_INVALID_CREDENTIALS:'存储凭证无效，请核对 Access Key / Secret Key 是否成对且有效。',
  STORAGE_CLEANUP_INVALID_CREDENTIALS:'历史探针清理使用的存储凭证无效，请在存储配置中核对凭证。',
  STORAGE_ACCOUNT_MISMATCH:'当前存储凭证所属 AWS 账号与原绑定账号不一致，请使用原账号凭证。',
  STORAGE_NOT_FOUND:'AWS 未找到目标资源，请核对桶名、区域和端点。',
  STORAGE_CONFIGURATION_ERROR:'项目存储能力验证未通过，请检查存储目标、桶版本控制、桶保护规则及服务端日志。',
  STORAGE_CLEANUP_CONFIGURATION_ERROR:'历史探针清理未通过，请检查桶版本控制、清理范围及服务端日志。'
}
const UPLOAD_REASONS: Readonly<Record<string,string>> = {
  STORAGE_PATH_TOO_LONG:'S3 路径太长，请缩短文件名或目录路径。',
  LEGACY_PROJECT_AMBIGUOUS:'存在多个可用项目，请先选择项目或在请求中填写 projectId。',
  LEGACY_PROJECT_REQUIRED:'没有可用的授权项目，请选择项目或先配置项目。',
  LEGACY_FOLDER_REQUIRED:'未找到唯一的项目根目录，请选择有效目录或填写 folderId。',
  LEGACY_CONFIG_NOT_IMPORTED:'该历史配置尚未完成发布单迁移，请完成迁移或从版本列表选择当前发布单。',
  LEGACY_FILE_URL_REQUIRED:'请使用文件中心已上传的 fileId，或文件中心生成的下载地址。',
  UPLOAD_TYPE_NOT_ALLOWED:'文件类型与扩展名不匹配，或不在允许上传的类型中，请核对文件类型或联系管理员调整上传策略。',
  UPLOAD_SIZE_OUT_OF_RANGE:'文件大小超出服务器允许范围，请减小文件或联系管理员调整大小限制。',
  UPLOAD_INVALID_SHA256:'文件 SHA-256 格式不正确，请重新选择文件计算校验值。',
  UPLOAD_INVALID_MD5:'文件 MD5 格式不正确，请重新计算校验值。'
}

export function publicErrorMessage(value: unknown, fallback: string): string {
  if (!value || typeof value !== 'object') return fallback
  const rawCode = Reflect.get(value, 'code')
  const code = typeof rawCode === 'number' ? Reflect.get(value, 'errorCode') : rawCode
  const detail=Reflect.get(value,'detail')
  const reason=detail&&typeof detail==='object'?Reflect.get(detail,'reason'):undefined
  if(code==='CONFLICT'&&reason==='PROJECT_MERCHANT_EXISTS')return '该商户号已关联 AWS 项目，请使用现有项目或选择其他商户号。'
  if(code==='CONFLICT'&&reason==='UPLOAD_NAME_EXISTS')return '同目录已有同名文件或 S3 对象，请更换文件名。更新图片请使用原文件的更新入口。'
  if(code==='CONFLICT'&&reason==='FOLDER_PATH_EXISTS')return '目录名称或对应的 S3 路径已被占用，请更换目录名称。'
  if(code==='FORBIDDEN'&&reason==='FOLDER_STORAGE_FORBIDDEN')return 'S3 拒绝创建目录，请检查应用凭证对项目 objects/ 前缀的 s3:PutObject 权限和桶策略。'
  if(code==='CONFLICT'&&typeof reason==='string'&&Object.hasOwn(STORAGE_REASONS,reason))return STORAGE_REASONS[reason]
  if(code==='INVALID_ARGUMENT'&&typeof reason==='string'&&Object.hasOwn(UPLOAD_REASONS,reason))return UPLOAD_REASONS[reason]
  return typeof code === 'string' && PUBLIC_ERROR_CODES[code] ? PUBLIC_ERROR_CODES[code] : fallback
}

export interface RequestFailureDetails {
  requestId?:string
  steps:{name:string;operation:string;requiredActions:string[];resource:string;awsRequestId?:string}[]
}
export function requestFailureDetails(error:unknown):RequestFailureDetails {
  const result:RequestFailureDetails={steps:[]}
  if(!(error instanceof Error)||!error.cause||typeof error.cause!=='object')return result
  const response=Reflect.get(error.cause,'response')
  const data=response&&typeof response==='object'?Reflect.get(response,'data'):undefined
  if(!data||typeof data!=='object')return result
  const requestId=Reflect.get(data,'requestId')
  if(typeof requestId==='string'&&/^[\w-]{1,128}$/.test(requestId))result.requestId=requestId
  const detail=Reflect.get(data,'detail')
  if(!detail||typeof detail!=='object'||!Object.hasOwn(STORAGE_REASONS,Reflect.get(detail,'reason')))return result
  const steps=Reflect.get(detail,'steps')
  if(Array.isArray(steps))for(const step of steps.slice(0,10)) {
    if(!step||typeof step!=='object')continue
    const {name,operation,requiredActions,resource,awsRequestId}=step
    if(typeof name!=='string'||typeof operation!=='string'||!/^s3:[A-Za-z]+$/.test(operation)||typeof resource!=='string'||!resource.startsWith('arn:')||!Array.isArray(requiredActions))continue
    result.steps.push({name:name.slice(0,100),operation,resource:resource.slice(0,1500),requiredActions:requiredActions.filter((x:unknown):x is string=>typeof x==='string'&&/^s3:[A-Za-z]+$/.test(x)),awsRequestId:typeof awsRequestId==='string'&&/^[\w-]{1,128}$/.test(awsRequestId)?awsRequestId:undefined})
  }
  return result
}

service.interceptors.response.use(
  (response: AxiosResponse) => {
    const res = response.data
    if (res.code !== undefined && res.code !== 200 && res.code !== 0) {
      const message = publicErrorMessage(res, '请求未能完成')
      if (!Reflect.get(response.config, 'silent')) ElMessage.error(message)
      return Promise.reject(new Error(message))
    }
    return res
  },
  async (error: AxiosError<{ code?: string; message?: string; msg?: string }>) => {
    if (error.code === 'ERR_CANCELED') return Promise.reject(error)
    const status = error.response?.status
    let message = '网络连接异常，请稍后重试'

    if (status === 401) {
      await handleUnauthorized()
      message = '登录状态已失效，请重新登录'
    } else if (status === 403) {
      message = '没有权限执行此操作'
    } else if (status && status >= 500) {
      message = '服务暂时不可用，请稍后重试'
    } else if (error.response) {
      message = publicErrorMessage(error.response.data, '请求未能完成')
    }

    if (!error.config || !Reflect.get(error.config, 'silent') || status === 401) ElMessage.error(message)
    return Promise.reject(new Error(message, { cause: error }))
  }
)

export interface TableResponse<T = unknown> {
  code: number
  msg: string
  rows: T[]
  total: number
}

export interface DataResponse<T = unknown> {
  code: number
  msg: string
  data: T
}

export default function request<T = unknown>(config: AxiosRequestConfig & { silent?: boolean }): Promise<T> {
  return service(config) as Promise<T>
}
