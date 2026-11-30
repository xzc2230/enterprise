import type { App } from 'vue'

export function setupDirectives(app: App) {
  app.directive('hasPermi', {
    mounted(el, binding) {
      void binding
      // 独立版默认展示全部按钮；接入 RuoYi 后可替换为权限校验
    }
  })
}
