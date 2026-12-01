import type { Pinia } from 'pinia'
import type { NavigationGuard, RouteLocationNormalized, RouteRecordNormalized, Router } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { setUnauthorizedHandler } from '@/utils/request'

interface PermissionReader {
  hasPermission(permission: string): boolean
}

declare module 'vue-router' {
  interface RouteMeta {
    public?: boolean
    permission?: string
    title?: string
    workspace?: boolean
    homeOrder?: number
  }
}

export function safeRedirect(value: unknown, fallback = '/'): string {
  if (typeof value !== 'string' || !value.startsWith('/') || value.startsWith('//')) return fallback
  return value === '/login' || value.startsWith('/login?') ? fallback : value
}

export function firstAccessibleRoute(
  auth: PermissionReader,
  routes: readonly RouteRecordNormalized[] = []
): string {
  const route = routes
    .filter(candidate => candidate.meta.workspace && candidate.path !== '/dashboard')
    .filter(candidate => !candidate.meta.permission || auth.hasPermission(candidate.meta.permission))
    .sort((left, right) => (left.meta.homeOrder ?? 1000) - (right.meta.homeOrder ?? 1000))[0]
  return route?.path ?? '/dashboard'
}

export function forbiddenRecoveryRoute(auth: PermissionReader, routes: readonly RouteRecordNormalized[] = []): string {
  return firstAccessibleRoute(auth, routes)
}

function loginRedirect(to: RouteLocationNormalized) {
  return { name: 'Login', query: { redirect: to.fullPath } }
}

export function createAuthGuard(pinia?: Pinia, workspaceRoutes: () => readonly RouteRecordNormalized[] = () => []): NavigationGuard {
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
        return safeRedirect(to.query.redirect, firstAccessibleRoute(auth, workspaceRoutes()))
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

    if (to.path === '/') return firstAccessibleRoute(auth, workspaceRoutes())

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
