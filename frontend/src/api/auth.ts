import request from '@/utils/request'

export interface LoginResult {
  accessToken: string
  expiresIn: number
}

export interface AuthProfile {
  userId: number
  username: string
  permissions: string[]
  merchantNos: string[]
  projectIds: number[]
}

interface Envelope<T> {
  data: T
}

export async function login(username: string, password: string): Promise<LoginResult> {
  const response = await request<Envelope<LoginResult>>({
    url: '/api/aws/auth/login',
    method: 'post',
    data: { username, password }
  })
  return response.data
}

export async function getAuthProfile(): Promise<AuthProfile> {
  const response = await request<Envelope<AuthProfile>>({
    url: '/api/aws/auth/me',
    method: 'get'
  })
  return response.data
}
