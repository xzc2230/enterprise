<template>
  <main class="error-page">
    <div class="status">403</div>
    <h1>无权访问此页面</h1>
    <p>你的账号没有所需权限，请联系管理员开通。</p>
    <el-button type="primary" @click="router.push('/')">返回首页</el-button>
  </main>
</template>

<script setup lang="ts">
import { useRouter } from 'vue-router'

const router = useRouter()
</script>

<style scoped>
.error-page { min-height: 100vh; display: grid; place-content: center; justify-items: center; color: #172033; background: #f5f7fb; }
.status { color: #2563eb; font-size: 76px; font-weight: 800; letter-spacing: -4px; }
h1 { margin: 10px 0 8px; }
p { margin: 0 0 24px; color: #64748b; }
</style>
