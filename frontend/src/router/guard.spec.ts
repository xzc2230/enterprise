/* @vitest-environment jsdom */
import { beforeEach, describe, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { createAuthGuard, firstAccessibleRoute, forbiddenRecoveryRoute, safeRedirect } from './guard'

const component = { template: '<div />' }

function testRouter() {
  const pinia = createPinia()
  setActivePinia(pinia)
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/login', name: 'Login', component, meta: { public: true } },
      { path: '/403', name: 'Forbidden', component, meta: { public: true } },
      { path: '/', component, meta: { public: true } },
      { path: '/protected', component, meta: { permission: 'aws:file:list' } },
      { path: '/dashboard', component, meta: { workspace: true, homeOrder: 1000 } },
      {
        path: '/version/config',
        component,
        meta: { permission: 'version:config:list', workspace: true, homeOrder: 200 }
      }
    ]
  })
  router.beforeEach(createAuthGuard(pinia, () => router.getRoutes()))
  return { router, auth: useAuthStore(pinia) }
}

describe('authentication route guard', () => {
  beforeEach(() => localStorage.clear())

  it('redirects an anonymous user and preserves the complete protected URL', async () => {
    const { router } = testRouter()
    await router.push('/protected?folder=12')

    expect(router.currentRoute.value.name).toBe('Login')
    expect(router.currentRoute.value.query.redirect).toBe('/protected?folder=12')
  })

  it('returns a signed-in user to the original protected route', async () => {
    const { router, auth } = testRouter()
    auth.accessToken = 'token'
    auth.expiresAt = Date.now() + 60_000
    auth.username = 'admin'
    auth.profileHydrated = true
    auth.permissions = ['*:*:*']

    await router.push('/login?redirect=/protected%3Ffolder=12')

    expect(router.currentRoute.value.fullPath).toBe('/protected?folder=12')
  })

  it('routes an authenticated user without the required permission to 403', async () => {
    const { router, auth } = testRouter()
    auth.accessToken = 'token'
    auth.expiresAt = Date.now() + 60_000
    auth.username = 'viewer'
    auth.profileHydrated = true

    await router.push('/protected')

    expect(router.currentRoute.value.name).toBe('Forbidden')
  })

  it.each([
    [['version:config:list'], '/version/config'],
    [['aws:file:list'], '/dashboard']
  ])('chooses the first permitted workspace when login has no redirect', async (permissions, expected) => {
    const { router, auth } = testRouter()
    auth.accessToken = 'token'
    auth.expiresAt = Date.now() + 60_000
    auth.username = 'scoped-user'
    auth.profileHydrated = true
    auth.permissions = permissions

    await router.push('/login')

    expect(router.currentRoute.value.fullPath).toBe(expected)
  })

  it('sends a user without any registered business route to the neutral dashboard', () => {
    const { router } = testRouter()
    const auth = { hasPermission: () => false }
    expect(firstAccessibleRoute(auth, router.getRoutes())).toBe('/dashboard')
    expect(forbiddenRecoveryRoute(auth, router.getRoutes())).toBe('/dashboard')
  })

  it('rejects protocol-relative and external redirect targets', () => {
    expect(safeRedirect('//evil.example')).toBe('/')
    expect(safeRedirect('https://evil.example')).toBe('/')
    expect(safeRedirect('/version/config')).toBe('/version/config')
  })
})
