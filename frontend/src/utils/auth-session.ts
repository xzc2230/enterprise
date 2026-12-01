export const AUTH_STORAGE_KEY = 'aws-file-center.auth'

export interface PersistedAuthSession {
  accessToken: string
  expiresAt: number
  userId?: number
  username?: string
  permissions?: string[]
  merchantNos?: string[]
  projectIds?: number[]
}

function storage(): Storage | undefined {
  return typeof window === 'undefined' ? undefined : window.localStorage
}

export function readAuthSession(): PersistedAuthSession | undefined {
  const raw = storage()?.getItem(AUTH_STORAGE_KEY)
  if (!raw) return undefined

  try {
    const value = JSON.parse(raw) as Partial<PersistedAuthSession>
    if (typeof value.accessToken !== 'string' || !value.accessToken) return undefined
    if (typeof value.expiresAt !== 'number' || value.expiresAt <= Date.now()) {
      clearAuthSession()
      return undefined
    }
    return {
      accessToken: value.accessToken,
      expiresAt: value.expiresAt,
      userId: typeof value.userId === 'number' ? value.userId : undefined,
      username: typeof value.username === 'string' ? value.username : undefined,
      permissions: Array.isArray(value.permissions) ? value.permissions.filter(item => typeof item === 'string') : [],
      merchantNos: Array.isArray(value.merchantNos) ? value.merchantNos.filter(item => typeof item === 'string') : [],
      projectIds: Array.isArray(value.projectIds) ? value.projectIds.filter(item => typeof item === 'number') : []
    }
  } catch {
    clearAuthSession()
    return undefined
  }
}

export function writeAuthSession(session: PersistedAuthSession): void {
  storage()?.setItem(AUTH_STORAGE_KEY, JSON.stringify(session))
}

export function clearAuthSession(): void {
  storage()?.removeItem(AUTH_STORAGE_KEY)
}
