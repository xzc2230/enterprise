import { defineStore } from 'pinia'
import { getAuthProfile, login as loginRequest, type AuthProfile } from '@/api/auth'
import {
  clearAuthSession,
  readAuthSession,
  writeAuthSession,
  type PersistedAuthSession
} from '@/utils/auth-session'

interface AuthState {
  accessToken: string
  expiresAt: number
  userId?: number
  username: string
  permissions: string[]
  merchantNos: string[]
  projectIds: number[]
  profileHydrated: boolean
}

function initialState(): AuthState {
  const saved = readAuthSession()
  return {
    accessToken: saved?.accessToken ?? '',
    expiresAt: saved?.expiresAt ?? 0,
    userId: saved?.userId,
    username: saved?.username ?? '',
    permissions: saved?.permissions ?? [],
    merchantNos: saved?.merchantNos ?? [],
    projectIds: saved?.projectIds ?? [],
    // A persisted profile is only a display cache. Revalidate the current
    // permissions with /me before entering a protected route after reload.
    profileHydrated: false
  }
}

export const useAuthStore = defineStore('auth', {
  state: initialState,
  getters: {
    isAuthenticated: state => Boolean(state.accessToken) && state.expiresAt > Date.now()
  },
  actions: {
    persist(): void {
      if (!this.accessToken) return
      const session: PersistedAuthSession = {
        accessToken: this.accessToken,
        expiresAt: this.expiresAt,
        userId: this.userId,
        username: this.username || undefined,
        permissions: this.permissions,
        merchantNos: this.merchantNos,
        projectIds: this.projectIds
      }
      writeAuthSession(session)
    },
    applyProfile(profile: AuthProfile): void {
      this.userId = profile.userId
      this.username = profile.username
      this.permissions = [...profile.permissions]
      this.merchantNos = [...profile.merchantNos]
      this.projectIds = [...profile.projectIds]
      this.profileHydrated = true
      this.persist()
    },
    async login(username: string, password: string): Promise<void> {
      this.logout()
      const result = await loginRequest(username.trim(), password)
      this.accessToken = result.accessToken
      this.expiresAt = Date.now() + Math.max(0, result.expiresIn) * 1000
      this.persist()
      try {
        await this.hydrate(true)
      } catch (error) {
        this.logout()
        throw error
      }
    },
    async hydrate(force = false): Promise<void> {
      if (!this.isAuthenticated) {
        this.logout()
        return
      }
      if (this.profileHydrated && !force) return
      this.applyProfile(await getAuthProfile())
    },
    logout(): void {
      this.accessToken = ''
      this.expiresAt = 0
      this.userId = undefined
      this.username = ''
      this.permissions = []
      this.merchantNos = []
      this.projectIds = []
      this.profileHydrated = false
      clearAuthSession()
    },
    hasPermission(permission: string): boolean {
      return this.permissions.includes('*:*:*') || this.permissions.includes(permission)
    }
  }
})
