<template>
  <el-container class="layout">
    <el-aside width="220px" class="aside">
      <div class="logo">版本管理</div>
      <el-menu :default-active="route.path" router>
        <el-menu-item index="/version/merchant">商户接口配置</el-menu-item>
        <el-menu-item index="/version/config">版本号管理</el-menu-item>
      </el-menu>
    </el-aside>
    <el-container>
      <el-header class="header">{{ pageTitle }}</el-header>
      <el-main>
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'

const route = useRoute()
const pageTitle = computed(() => (route.meta.title as string) || '版本管理')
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
  font-size: 18px;
  font-weight: 600;
  border-bottom: 1px solid #eee;
}
</style>
