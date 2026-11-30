<template>
  <div class="aws-upload">
    <el-upload
      :show-file-list="false"
      :http-request="handleUpload"
      :disabled="uploading"
    >
      <el-button type="primary" :loading="uploading">{{ buttonText }}</el-button>
    </el-upload>
    <div v-if="modelValue" class="url-preview">
      <el-link :href="modelValue" target="_blank" type="primary">{{ modelValue }}</el-link>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { uploadHot, uploadPackage } from '@/api/version/upload'

const props = withDefaults(
  defineProps<{
    modelValue?: string
    uploadType?: 'package' | 'hot'
    buttonText?: string
  }>(),
  {
    modelValue: '',
    uploadType: 'package',
    buttonText: '上传到 AWS S3'
  }
)

const emit = defineEmits<{
  'update:modelValue': [string]
  uploaded: [{ url: string; md5?: string; size?: number }]
}>()

const uploading = ref(false)

async function handleUpload(options: { file: File }) {
  uploading.value = true
  try {
    const api = props.uploadType === 'hot' ? uploadHot : uploadPackage
    const res = await api(options.file)
    const data = res.data
    emit('update:modelValue', data.url)
    emit('uploaded', { url: data.url, md5: data.md5, size: data.size })
    ElMessage.success('上传成功')
  } catch {
    ElMessage.error('上传失败，请确认后端 aws.s3.enabled=true 且密钥已配置')
  } finally {
    uploading.value = false
  }
}
</script>

<style scoped>
.aws-upload {
  width: 100%;
}
.url-preview {
  margin-top: 8px;
  word-break: break-all;
}
</style>
