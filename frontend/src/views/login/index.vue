<template>
  <main class="login-page">
    <section class="brand-panel">
      <div class="brand-mark">EFS</div>
      <div>
        <p class="eyebrow">ENTERPRISE FILE SERVICE</p>
        <h1>把版本、文件与账单<br />收进一个可信工作台</h1>
        <p class="description">统一管理多区域对象存储、项目目录、发布版本与用量账单。</p>
      </div>
      <div class="security-note">受权限与项目边界保护</div>
    </section>

    <section class="form-panel">
      <div class="login-card">
        <p class="eyebrow">ADMIN CONSOLE</p>
        <h2>登录管理后台</h2>
        <p class="hint">使用企业账号继续</p>

        <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @keyup.enter="submit">
          <el-form-item label="账号" prop="username">
            <el-input v-model="form.username" size="large" autocomplete="username" placeholder="请输入账号" autofocus />
          </el-form-item>
          <el-form-item label="密码" prop="password">
            <el-input
              v-model="form.password"
              size="large"
              type="password"
              autocomplete="current-password"
              placeholder="请输入密码"
              show-password
            />
          </el-form-item>
          <el-button class="submit" type="primary" size="large" :loading="submitting" @click="submit">登录</el-button>
        </el-form>
      </div>
    </section>
  </main>
</template>

<script setup lang="ts">
import { reactive, ref } from 'vue'
import type { FormInstance, FormRules } from 'element-plus'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { firstAccessibleRoute, safeRedirect } from '@/router/guard'

const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
const formRef = ref<FormInstance>()
const submitting = ref(false)
const form = reactive({ username: '', password: '' })
const rules: FormRules = {
  username: [{ required: true, message: '请输入账号', trigger: 'blur' }],
  password: [{ required: true, message: '请输入密码', trigger: 'blur' }]
}

async function submit() {
  if (submitting.value || !(await formRef.value?.validate().catch(() => false))) return
  submitting.value = true
  try {
    await auth.login(form.username, form.password)
    await router.replace(safeRedirect(route.query.redirect, firstAccessibleRoute(auth, router.getRoutes())))
  } catch {
    // The request layer presents a sanitized, user-facing error.
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.login-page {
  min-height: 100vh;
  display: grid;
  grid-template-columns: minmax(360px, 0.95fr) minmax(480px, 1.05fr);
  color: #162033;
  background: #f3f6fb;
}
.brand-panel {
  position: relative;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  overflow: hidden;
  padding: 64px clamp(42px, 7vw, 108px);
  color: white;
  background: linear-gradient(145deg, #101a34 0%, #172b58 55%, #176b87 140%);
}
.brand-panel::after {
  position: absolute;
  right: -140px;
  bottom: -150px;
  width: 440px;
  height: 440px;
  border: 1px solid rgb(255 255 255 / 18%);
  border-radius: 50%;
  box-shadow: 0 0 0 78px rgb(255 255 255 / 4%), 0 0 0 156px rgb(255 255 255 / 3%);
  content: '';
}
.brand-mark {
  width: 52px;
  height: 52px;
  display: grid;
  place-items: center;
  border: 1px solid rgb(255 255 255 / 34%);
  border-radius: 14px;
  font-weight: 800;
  letter-spacing: 1px;
}
.eyebrow { margin: 0 0 16px; color: #4ac6d5; font-size: 12px; font-weight: 800; letter-spacing: 2px; }
.brand-panel h1 { margin: 0; font-size: clamp(36px, 4.3vw, 62px); line-height: 1.15; letter-spacing: -2px; }
.description { max-width: 520px; margin-top: 28px; color: #bccbe2; font-size: 17px; line-height: 1.8; }
.security-note { position: relative; z-index: 1; color: #9fb2ce; font-size: 13px; }
.form-panel { display: grid; place-items: center; padding: 48px; }
.login-card { width: min(100%, 410px); }
.login-card h2 { margin: 0; color: #172033; font-size: 34px; letter-spacing: -1px; }
.hint { margin: 10px 0 36px; color: #7b879c; }
.submit { width: 100%; margin-top: 10px; font-weight: 700; }
:deep(.el-input__wrapper) { border-radius: 9px; box-shadow: 0 0 0 1px #d8deea inset; }
:deep(.el-form-item__label) { color: #3c475b; font-weight: 650; }
@media (max-width: 800px) {
  .login-page { grid-template-columns: 1fr; }
  .brand-panel { min-height: 260px; padding: 34px; }
  .brand-panel h1 { font-size: 34px; }
  .brand-mark, .security-note { display: none; }
  .form-panel { padding: 44px 28px; }
}
</style>
