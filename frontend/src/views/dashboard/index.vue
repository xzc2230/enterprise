<template>
  <main class="dashboard">
    <section class="welcome">
      <p class="eyebrow">ENTERPRISE FILE SERVICE</p>
      <h1>你好，{{ auth.username || '用户' }}</h1>
      <p>你的登录状态和数据范围已经确认。请从左侧进入有权访问的业务模块。</p>
    </section>

    <section class="scope-grid" aria-label="账号数据范围">
      <article>
        <span>可访问商户</span>
        <strong>{{ auth.merchantNos.length }}</strong>
      </article>
      <article>
        <span>可访问项目</span>
        <strong>{{ auth.projectIds.length }}</strong>
      </article>
      <article>
        <span>已授予权限</span>
        <strong>{{ auth.permissions.includes('*:*:*') ? '管理员' : auth.permissions.length }}</strong>
      </article>
    </section>

    <el-alert
      v-if="!hasBusinessPermission"
      title="当前账号尚未分配业务权限"
      description="你仍可安全停留在工作台；请联系管理员分配所需的项目和操作权限。"
      type="info"
      :closable="false"
      show-icon
    />
  </main>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const hasBusinessPermission = computed(() => auth.permissions.length > 0)
</script>

<style scoped>
.dashboard { max-width: 1100px; margin: 0 auto; padding: 28px 12px; }
.welcome { padding: 36px 40px; border: 1px solid #dbe3ef; border-radius: 18px; background: linear-gradient(135deg, #fff, #f3f8ff); }
.eyebrow { margin: 0 0 10px; color: #1677a5; font-size: 12px; font-weight: 800; letter-spacing: 1.8px; }
h1 { margin: 0 0 10px; color: #172033; font-size: 34px; }
.welcome p:last-child { margin: 0; color: #66758a; line-height: 1.7; }
.scope-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 18px; margin: 22px 0; }
.scope-grid article { display: flex; align-items: center; justify-content: space-between; padding: 24px; border: 1px solid #e1e7f0; border-radius: 14px; background: #fff; }
.scope-grid span { color: #6c788c; }
.scope-grid strong { color: #172033; font-size: 24px; }
@media (max-width: 720px) { .scope-grid { grid-template-columns: 1fr; } .welcome { padding: 28px; } }
</style>
