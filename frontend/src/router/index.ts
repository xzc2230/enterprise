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
      redirect: '/version/merchant',
      children: [
        {
          path: 'version/merchant',
          name: 'VersionMerchant',
          component: () => import('@/views/version/merchant/index.vue'),
          meta: { title: '商户接口配置', permission: 'version:merchant:list' }
        },
        {
          path: 'version/config',
          name: 'VersionConfig',
          component: () => import('@/views/version/config/index.vue'),
          meta: { title: '版本号管理', permission: 'version:config:list' }
        }
      ]
    }
  ]
})

router.beforeEach(createAuthGuard())

export default router
