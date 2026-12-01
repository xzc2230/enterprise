import type { Pinia } from 'pinia'
import type { NavigationGuard, RouteLocationNormalized, Router } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { setUnauthorizedHandler } from '@/utils/request'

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

function loginRedirect(to: RouteLocationNormalized) {
  return { name: 'Login', query: { redirect: to.fullPath } }
}

export function createAuthGuard(pinia?: Pinia): NavigationGuard {
  return async to => {
    const auth = useAuthStore(pinia)

    if (to.meta.public) {
      if (to.name === 'Login' && auth.isAuthenticated) {
        return safeRedirect(to.query.redirect)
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
