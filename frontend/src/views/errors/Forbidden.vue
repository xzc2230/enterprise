<template>
  <main class="error-page">
    <div class="status">403</div>
    <h1>无权访问此页面</h1>
    <p>你的账号没有所需权限，请联系管理员开通。</p>
    <el-button type="primary" @click="returnToWorkspace">{{ returnLabel }}</el-button>
  </main>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { forbiddenRecoveryRoute } from '@/router/guard'

const router = useRouter()
const auth = useAuthStore()
const destination = computed(() => forbiddenRecoveryRoute(auth))
const returnLabel = computed(() => destination.value === '/login' ? '重新登录' : '返回工作台')

async function returnToWorkspace() {
  if (destination.value === '/login') {
    auth.logout()
    await router.replace({ name: 'Login' })
    return
  }
  await router.replace(destination.value)
}
</script>

<style scoped>
.error-page { min-height: 100vh; display: grid; place-content: center; justify-items: center; color: #172033; background: #f5f7fb; }
.status { color: #2563eb; font-size: 76px; font-weight: 800; letter-spacing: -4px; }
h1 { margin: 10px 0 8px; }
p { margin: 0 0 24px; color: #64748b; }
</style>
