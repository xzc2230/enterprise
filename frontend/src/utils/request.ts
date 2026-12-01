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

function safeServerMessage(value: unknown, fallback: string): string {
  if (typeof value !== 'string' || !value.trim()) return fallback
  const message = value.trim()
  if (message.length > 160 || /(?:amazon|aws|s3|stack|trace|exception|sql|jdbc|request.?id|secret|credential)/i.test(message)) {
    return fallback
  }
  return message
}

service.interceptors.response.use(
  (response: AxiosResponse) => {
    const res = response.data
    if (res.code !== undefined && res.code !== 200 && res.code !== 0) {
      const message = safeServerMessage(res.msg || res.message, '请求未能完成')
      ElMessage.error(message)
      return Promise.reject(new Error(message))
    }
    return res
  },
  async (error: AxiosError<{ message?: string; msg?: string }>) => {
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
      message = safeServerMessage(error.response.data?.message || error.response.data?.msg, '请求未能完成')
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
