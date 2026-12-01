/* @vitest-environment jsdom */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { getAuthProfile, login } from '@/api/auth'
import { AUTH_STORAGE_KEY } from '@/utils/auth-session'
import { handleUnauthorized, setUnauthorizedHandler } from '@/utils/request'
import { useAuthStore } from './auth'

vi.mock('@/api/auth', () => ({
  login: vi.fn(),
  getAuthProfile: vi.fn()
}))

const profile = {
  userId: 7,
  username: 'operator',
  permissions: ['aws:file:list', 'aws:file:upload'],
  merchantNos: ['M10001'],
  projectIds: [21]
}

describe('auth store', () => {
  beforeEach(() => {
    localStorage.clear()
    setUnauthorizedHandler(undefined)
    setActivePinia(createPinia())
    vi.clearAllMocks()
  })

  it('persists the token and hydrated permission scope after login', async () => {
    vi.mocked(login).mockResolvedValue({ accessToken: 'signed-token', expiresIn: 1800 })
    vi.mocked(getAuthProfile).mockResolvedValue(profile)

    const auth = useAuthStore()
    await auth.login(' operator ', 'secret')

    expect(login).toHaveBeenCalledWith('operator', 'secret')
    expect(auth.hasPermission('aws:file:upload')).toBe(true)
    expect(auth.hasPermission('aws:file:remove')).toBe(false)
    expect(JSON.parse(localStorage.getItem(AUTH_STORAGE_KEY)!)).toMatchObject({
      accessToken: 'signed-token',
      username: 'operator',
      permissions: profile.permissions
    })
  })

  it('restores a non-expired session and supports the wildcard permission', () => {
    localStorage.setItem(AUTH_STORAGE_KEY, JSON.stringify({
      accessToken: 'restored-token',
      expiresAt: Date.now() + 60_000,
      username: 'admin',
      permissions: ['*:*:*']
    }))
    setActivePinia(createPinia())

    const auth = useAuthStore()
    expect(auth.isAuthenticated).toBe(true)
    expect(auth.hasPermission('aws:bill:freeze')).toBe(true)
  })

  it('clears both memory and persisted credentials on logout', () => {
    const auth = useAuthStore()
    auth.accessToken = 'token'
    auth.expiresAt = Date.now() + 60_000
    auth.persist()

    auth.logout()

    expect(auth.isAuthenticated).toBe(false)
    expect(localStorage.getItem(AUTH_STORAGE_KEY)).toBeNull()
  })

  it('clears auth state when the HTTP layer reports a 401', async () => {
    const auth = useAuthStore()
    auth.accessToken = 'expired-token'
    auth.expiresAt = Date.now() + 60_000
    auth.persist()
    setUnauthorizedHandler(() => auth.logout())

    await handleUnauthorized()

    expect(auth.accessToken).toBe('')
    expect(localStorage.getItem(AUTH_STORAGE_KEY)).toBeNull()
  })
})
