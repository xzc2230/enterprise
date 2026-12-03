<template>
  <el-container class="layout">
    <el-aside width="220px" class="aside">
      <div class="logo">企业文件中心</div>
      <el-menu :default-active="route.path" router>
        <el-menu-item index="/dashboard">工作台</el-menu-item>
        <el-menu-item v-if="auth.hasPermission('aws:file:list')" index="/aws/files">AWS 文件中心</el-menu-item>
        <el-menu-item v-if="auth.hasPermission('aws:project:list')" index="/aws/projects">AWS 项目管理</el-menu-item>
        <el-menu-item v-if="auth.hasPermission('aws:storage:list')" index="/aws/storage">AWS 存储配置</el-menu-item>
        <el-menu-item v-if="auth.hasPermission('aws:storage:list')" index="/aws/permissions">AWS 权限配置指南</el-menu-item>
        <el-menu-item v-if="auth.hasPermission('aws:release:list')" index="/aws/releases">AWS 发布单</el-menu-item>
        <el-menu-item v-if="auth.hasPermission('aws:bill:list')" index="/aws/bills">AWS 项目账单</el-menu-item>
        <el-menu-item v-if="auth.hasPermission('version:merchant:list')" index="/version/merchant">商户接口配置</el-menu-item>
        <el-menu-item v-if="auth.hasPermission('version:config:list')" index="/version/config">版本号管理</el-menu-item>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="header">
        <span>{{ pageTitle }}</span>
        <div class="account">
          <span>{{ auth.username }}</span>
          <el-button link type="primary" @click="handleLogout">退出登录</el-button>
        </div>
      </el-header>
      <el-main>
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const pageTitle = computed(() => (route.meta.title as string) || '版本管理')

async function handleLogout() {
  auth.logout()
  await router.replace({ name: 'Login' })
}
</script>

<style scoped>
.layout {
  min-height: 100vh;
}
.aside {
  background: #001529;
  color: #fff;
}
.logo {
  height: 56px;
  line-height: 56px;
  text-align: center;
  font-weight: 600;
  color: #fff;
}
.header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 18px;
  font-weight: 600;
  border-bottom: 1px solid #eee;
}
.account {
  display: flex;
  align-items: center;
  gap: 14px;
  color: #64748b;
  font-size: 14px;
  font-weight: 400;
}
</style>
