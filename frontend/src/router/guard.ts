import type { Pinia } from 'pinia'
import type { NavigationGuard, RouteLocationNormalized, Router } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { setUnauthorizedHandler } from '@/utils/request'

interface PermissionReader {
  hasPermission(permission: string): boolean
}

const WORKSPACE_ENTRIES = [
  { permission: 'version:merchant:list', path: '/version/merchant' },
  { permission: 'version:config:list', path: '/version/config' },
  { permission: 'aws:file:list', path: '/aws/files' },
  { permission: 'aws:storage:list', path: '/aws/storage' },
  { permission: 'aws:project:list', path: '/aws/projects' },
  { permission: 'aws:release:list', path: '/aws/releases' },
  { permission: 'aws:bill:list', path: '/aws/bills' }
] as const

declare module 'vue-router' {
  interface RouteMeta {
    public?: boolean
    permission?: string
    title?: string
  }
}

export function safeRedirect(value: unknown, fallback = '/'): string {
  if (typeof value !== 'string' || !value.startsWith('/') || value.startsWith('//')) return fallback
  return value === '/login' || value.startsWith('/login?') ? fallback : value
}

export function firstAccessibleRoute(auth: PermissionReader): string {
  return WORKSPACE_ENTRIES.find(entry => auth.hasPermission(entry.permission))?.path ?? '/403'
}

export function forbiddenRecoveryRoute(auth: PermissionReader): string {
  const destination = firstAccessibleRoute(auth)
  return destination === '/403' ? '/login' : destination
}

function loginRedirect(to: RouteLocationNormalized) {
  return { name: 'Login', query: { redirect: to.fullPath } }
}

export function createAuthGuard(pinia?: Pinia): NavigationGuard {
  return async to => {
    const auth = useAuthStore(pinia)

    if (to.meta.public) {
      if (to.name === 'Login' && auth.isAuthenticated) {
        try {
          await auth.hydrate()
        } catch {
          auth.logout()
          return true
        }
        return safeRedirect(to.query.redirect, firstAccessibleRoute(auth))
      }
      return true
    }

    if (!auth.isAuthenticated) {
      auth.logout()
      return loginRedirect(to)
    }

    try {
      await auth.hydrate()
    } catch {
      auth.logout()
      return loginRedirect(to)
    }

    if (to.path === '/') return firstAccessibleRoute(auth)

    if (to.meta.permission && !auth.hasPermission(to.meta.permission)) {
      return { name: 'Forbidden' }
    }
    return true
  }
}

export function installAuthFailureHandler(router: Router, pinia: Pinia): void {
  setUnauthorizedHandler(async () => {
    const original = router.currentRoute.value.fullPath
    useAuthStore(pinia).logout()
    if (router.currentRoute.value.name !== 'Login') {
      await router.replace({ name: 'Login', query: { redirect: original } })
    }
  })
}
