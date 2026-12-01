import type { App } from 'vue'
import { useAuthStore } from '@/stores/auth'

function requiredPermissions(value: unknown): string[] {
  if (typeof value === 'string') return [value]
  return Array.isArray(value) ? value.filter(item => typeof item === 'string') : []
}

export function setupDirectives(app: App) {
  app.directive('hasPermi', {
    mounted(el, binding) {
      const required = requiredPermissions(binding.value)
      const auth = useAuthStore()
      if (!required.length || !required.some(permission => auth.hasPermission(permission))) {
        el.parentNode?.removeChild(el)
      }
    }
  })
}
