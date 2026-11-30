import { createRouter, createWebHistory } from 'vue-router'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/',
      component: () => import('@/layout/AdminLayout.vue'),
      redirect: '/version/merchant',
      children: [
        {
          path: 'version/merchant',
          name: 'VersionMerchant',
          component: () => import('@/views/version/merchant/index.vue'),
          meta: { title: '商户接口配置' }
        },
        {
          path: 'version/config',
          name: 'VersionConfig',
          component: () => import('@/views/version/config/index.vue'),
          meta: { title: '版本号管理' }
        }
      ]
    }
  ]
})

export default router
