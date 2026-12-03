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
    <small v-if="statusText">{{ statusText }}</small>
  </div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { getUploadStatus, uploadHot, uploadPackage, type UploadContext } from '@/api/version/upload'

const props = withDefaults(
  defineProps<{
    modelValue?: string
    uploadType?: 'package' | 'hot'
    buttonText?: string
    context?: UploadContext
  }>(),
  {
    modelValue: '',
    uploadType: 'package',
    buttonText: '上传到 AWS S3'
  }
)

const emit = defineEmits<{
  'update:modelValue': [string]
  uploaded: [{ url: string; md5?: string; size?: number; fileId: number; projectId: number }]
}>()

const uploading = ref(false)
const statusText = ref('')
let controller: AbortController | undefined
function pause(signal: AbortSignal): Promise<void> {
  return new Promise(resolve => {
    const finish = () => { clearTimeout(timer); signal.removeEventListener('abort', finish); resolve() }
    const timer = setTimeout(finish, 1500)
    signal.addEventListener('abort', finish, {once:true})
    if (signal.aborted) finish()
  })
}

async function handleUpload(options: { file: File }) {
  if (uploading.value) return
  const task = new AbortController()
  controller = task
  uploading.value = true
  statusText.value = '正在上传文件'
  try {
    const api = props.uploadType === 'hot' ? uploadHot : uploadPackage
    const res = await api(options.file, props.context ?? {}, crypto.randomUUID(), task.signal)
    if (task.signal.aborted) return
    let data = res.data
    const deadline = Date.now() + 20 * 60 * 1000
    while (data.status === 'UPLOADING' && !task.signal.aborted) {
      statusText.value = '上传完成，正在校验文件'
      data = (await getUploadStatus(data.fileId, task.signal)).data
      if (task.signal.aborted) return
      if (data.status === 'UPLOADING') {
        if (Date.now() > deadline) throw new Error('文件仍在校验，请稍后到文件中心查看状态')
        await pause(task.signal)
      }
    }
    if (task.signal.aborted) return
    if (data.status !== 'AVAILABLE' || !data.url) throw new Error('文件校验失败或不可下载，请查看文件状态后重新上传')
    emit('update:modelValue', data.url)
    emit('uploaded', { url: data.url, md5: data.md5, size: data.size, fileId: data.fileId, projectId: data.projectId })
    statusText.value = '文件已可用'
    ElMessage.success('上传成功')
  } catch (error) {
    if (task.signal.aborted) return
    statusText.value = error instanceof Error ? error.message : '上传失败，请稍后重试'
    ElMessage.error(statusText.value)
  } finally {
    uploading.value = false
  }
}
onBeforeUnmount(() => controller?.abort())
defineExpose({handleUpload})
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
