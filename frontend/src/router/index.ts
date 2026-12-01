import { createRouter, createWebHistory } from 'vue-router'
import { createAuthGuard } from './guard'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/login',
      name: 'Login',
      component: () => import('@/views/login/index.vue'),
      meta: { title: '登录', public: true }
    },
    {
      path: '/403',
      name: 'Forbidden',
      component: () => import('@/views/errors/Forbidden.vue'),
      meta: { title: '无权访问', public: true }
    },
    {
      path: '/',
      component: () => import('@/layout/AdminLayout.vue'),
      children: [
        {
          path: 'dashboard',
          name: 'Dashboard',
          component: () => import('@/views/dashboard/index.vue'),
          meta: { title: '工作台', workspace: true, homeOrder: 1000 }
        },
        {
          path: 'version/merchant',
          name: 'VersionMerchant',
          component: () => import('@/views/version/merchant/index.vue'),
          meta: { title: '商户接口配置', permission: 'version:merchant:list', workspace: true, homeOrder: 100 }
        },
        {
          path: 'version/config',
          name: 'VersionConfig',
          component: () => import('@/views/version/config/index.vue'),
          meta: { title: '版本号管理', permission: 'version:config:list', workspace: true, homeOrder: 200 }
        }
      ]
    }
  ]
})

router.beforeEach(createAuthGuard(undefined, () => router.getRoutes()))

export default router
