import { createRouter, createWebHistory } from 'vue-router'
import { createAuthGuard } from './guard'
import { localFileCenterDestination } from './localFileCenter'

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
        },
        {
          path: 'aws/files',
          name: 'AwsFiles',
          component: () => import('@/views/aws/files/index.vue'),
          meta: { title: 'AWS 文件中心', permission: 'aws:file:list', workspace: true, homeOrder: 10 }
        },
        {
          path: 'aws/projects',
          name: 'AwsProjects',
          component: () => import('@/views/aws/project/index.vue'),
          meta: { title: 'AWS 项目管理', permission: 'aws:project:list', workspace: true, homeOrder: 20 }
        },
        {
          path: 'aws/storage',
          name: 'AwsStorage',
          component: () => import('@/views/aws/storage/index.vue'),
          meta: { title: 'AWS 存储配置', permission: 'aws:storage:list', workspace: true, homeOrder: 30 }
        },
        {
          path: 'aws/permissions',
          name: 'AwsPermissions',
          component: () => import('@/views/aws/storage/PermissionGuide.vue'),
          meta: { title: 'AWS 权限配置指南', permission: 'aws:storage:list', workspace: true, homeOrder: 35 }
        },
        {
          path: 'aws/releases',
          name: 'AwsReleases',
          component: () => import('@/views/aws/release/index.vue'),
          meta: { title: 'AWS 发布单', permission: 'aws:release:list' }
        },
        {
          path: 'aws/bills',
          name: 'AwsBills',
          component: () => import('@/views/aws/billing/index.vue'),
          meta: { title: 'AWS 项目账单', permission: 'aws:bill:list' }
        },
        {
          path: 'aws/bills/:id',
          name: 'AwsBillDetail',
          component: () => import('@/views/aws/billing/detail.vue'),
          meta: { title: 'AWS 账单明细', permission: 'aws:bill:list' }
        }
      ]
    }
  ]
})

if (import.meta.env.DEV) router.beforeEach(to => {
  if (to.name !== 'AwsFiles') return
  const destination = localFileCenterDestination(window.location, to.fullPath)
  if (destination) {
    window.location.replace(destination)
    return false
  }
})
router.beforeEach(createAuthGuard(undefined, () => router.getRoutes()))

export default router
