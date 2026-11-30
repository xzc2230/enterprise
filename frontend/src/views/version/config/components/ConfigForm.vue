<template>
  <el-drawer v-model="visible" :title="title" size="520px" append-to-body @closed="handleClosed">
    <el-form ref="formRef" :model="form" :rules="rules" label-width="110px">
      <el-form-item label="商户号" prop="merchantNo">
        <el-select
          v-model="form.merchantNo"
          filterable
          allow-create
          placeholder="选择或输入商户号"
          style="width: 100%"
          :disabled="isPublished"
        >
          <el-option v-for="m in merchantOptions" :key="m" :label="m" :value="m" />
        </el-select>
      </el-form-item>
      <el-form-item label="平台" prop="platform">
        <el-select v-model="form.platform" :disabled="isPublished" style="width: 100%">
          <el-option label="Android" value="android" />
          <el-option label="iOS" value="ios" />
        </el-select>
      </el-form-item>
      <el-form-item label="渠道" prop="channel">
        <el-select v-model="form.channel" :disabled="isPublished" style="width: 100%">
          <el-option label="official" value="official" />
          <el-option label="appstore" value="appstore" />
          <el-option label="huawei" value="huawei" />
          <el-option label="xiaomi" value="xiaomi" />
        </el-select>
      </el-form-item>
      <el-form-item label="类型" prop="configType">
        <el-radio-group v-model="form.configType" :disabled="isPublished || !!form.id">
          <el-radio value="package">整包更新</el-radio>
          <el-radio value="hot">热更新</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="版本号" prop="version">
        <el-input v-model="form.version" placeholder="1.4.0" :disabled="isPublished" />
      </el-form-item>

      <template v-if="form.configType === 'package'">
        <el-form-item label="最低版本" prop="minVersion">
          <el-input v-model="form.minVersion" :disabled="isPublished" />
        </el-form-item>
        <el-form-item label="下载地址" prop="downloadUrl">
          <el-input v-model="form.downloadUrl" :disabled="isPublished" />
          <AwsUpload
            v-if="!isPublished"
            v-model="form.downloadUrl"
            upload-type="package"
            class="mt8"
            @uploaded="onPackageUploaded"
          />
        </el-form-item>
        <el-form-item label="MD5" prop="fileMd5">
          <el-input v-model="form.fileMd5" :disabled="isPublished" />
        </el-form-item>
        <el-form-item label="跳转商店" prop="redirectToStore">
          <el-switch v-model="form.redirectToStore" :disabled="isPublished" />
        </el-form-item>
      </template>

      <template v-else>
        <el-form-item label="Manifest" prop="manifestUrl">
          <el-input v-model="form.manifestUrl" :disabled="isPublished" />
          <AwsUpload
            v-if="!isPublished"
            v-model="form.manifestUrl"
            upload-type="hot"
            button-text="上传 Manifest 到 S3"
            class="mt8"
            @uploaded="onHotUploaded"
          />
        </el-form-item>
      </template>

      <el-form-item label="强制更新" prop="forceUpdate">
        <el-switch v-model="form.forceUpdate" :disabled="isPublished" />
      </el-form-item>
      <el-form-item label="大小(字节)" prop="fileSize">
        <el-input-number v-model="form.fileSize" :min="0" style="width: 100%" :disabled="isPublished" />
      </el-form-item>
      <el-form-item label="标题" prop="title">
        <el-input v-model="form.title" />
      </el-form-item>
      <el-form-item label="更新说明" prop="content">
        <el-input v-model="form.content" type="textarea" :rows="4" />
      </el-form-item>
      <el-alert
        v-if="isPublished"
        type="warning"
        :closable="false"
        title="已发布配置仅可修改标题与说明；改版本请使用复制后升版再发布"
        class="mb8"
      />
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitLoading" @click="submitForm">保存</el-button>
    </template>
  </el-drawer>
</template>

<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import type { FormInstance, FormRules } from 'element-plus'
import { ElMessage } from 'element-plus'
import { addConfig, updateConfig, type VersionConfig } from '@/api/version/config'
import AwsUpload from '@/components/AwsUpload/index.vue'

const props = defineProps<{
  merchantOptions: string[]
}>()

const emit = defineEmits<{
  success: []
}>()

const visible = ref(false)
const title = ref('')
const submitLoading = ref(false)
const formRef = ref<FormInstance>()

const defaultForm = (): VersionConfig => ({
  merchantNo: '',
  platform: 'android',
  channel: 'official',
  configType: 'package',
  version: '',
  minVersion: '',
  forceUpdate: false,
  downloadUrl: '',
  manifestUrl: '',
  redirectToStore: false,
  title: '',
  content: ''
})

const form = ref<VersionConfig>(defaultForm())

const isPublished = computed(() => form.value.status === 'published')

const rules = computed<FormRules>(() => {
  const base: FormRules = {
    merchantNo: [{ required: true, message: '请选择商户号', trigger: 'change' }],
    platform: [{ required: true, message: '请选择平台', trigger: 'change' }],
    channel: [{ required: true, message: '请选择渠道', trigger: 'change' }],
    configType: [{ required: true, message: '请选择类型', trigger: 'change' }],
    version: [{ required: true, message: '版本号不能为空', trigger: 'blur' }]
  }
  if (form.value.configType === 'package') {
    base.minVersion = [{ required: true, message: '最低版本不能为空', trigger: 'blur' }]
    base.downloadUrl = [{ required: true, message: '下载地址不能为空', trigger: 'blur' }]
  } else {
    base.manifestUrl = [{ required: true, message: 'manifestUrl 不能为空', trigger: 'blur' }]
  }
  return base
})

watch(
  () => form.value.configType,
  () => {
    formRef.value?.clearValidate()
  }
)

function onPackageUploaded(payload: { url: string; md5?: string; size?: number }) {
  form.value.downloadUrl = payload.url
  if (payload.md5) {
    form.value.fileMd5 = payload.md5
  }
  if (payload.size) {
    form.value.fileSize = payload.size
  }
}

function onHotUploaded(payload: { url: string; size?: number }) {
  form.value.manifestUrl = payload.url
  if (payload.size) {
    form.value.fileSize = payload.size
  }
}

function open(row?: VersionConfig) {
  form.value = row ? { ...row } : defaultForm()
  title.value = row?.id ? '编辑版本配置' : '新增版本配置'
  visible.value = true
}

function handleClosed() {
  formRef.value?.resetFields()
  form.value = defaultForm()
}

function submitForm() {
  formRef.value?.validate(valid => {
    if (!valid) return
    submitLoading.value = true
    const req = form.value.id ? updateConfig(form.value) : addConfig(form.value)
    req
      .then(() => {
        ElMessage.success('保存成功')
        visible.value = false
        emit('success')
      })
      .finally(() => {
        submitLoading.value = false
      })
  })
}

defineExpose({ open })
</script>

<style scoped>
.mt8 {
  margin-top: 8px;
}
</style>
