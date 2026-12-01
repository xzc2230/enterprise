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

export function publicErrorMessage(value: unknown, fallback: string): string {
  if (!value || typeof value !== 'object') return fallback
  const code = Reflect.get(value, 'code')
  return typeof code === 'string' && PUBLIC_ERROR_CODES[code] ? PUBLIC_ERROR_CODES[code] : fallback
}

service.interceptors.response.use(
  (response: AxiosResponse) => {
    const res = response.data
    if (res.code !== undefined && res.code !== 200 && res.code !== 0) {
      const message = publicErrorMessage(res, '请求未能完成')
      ElMessage.error(message)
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

    ElMessage.error(message)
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

export default function request<T = unknown>(config: AxiosRequestConfig): Promise<T> {
  return service(config) as Promise<T>
}
