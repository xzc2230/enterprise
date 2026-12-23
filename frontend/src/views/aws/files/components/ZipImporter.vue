<template>
  <div class="zip-importer">
    <p class="target">{{ targetLabel }}</p>
    <el-form label-position="top" @submit.prevent="submit">
      <el-form-item label="新版本子目录">
        <el-input v-model="version" placeholder="例如 1.4.0" maxlength="32" :disabled="busy || Boolean(resuming || linkedResume)" />
      </el-form-item>
      <el-form-item label="ZIP 压缩包（最多 256 MiB）">
        <input ref="fileInput" type="file" accept=".zip,application/zip" :disabled="busy || Boolean(linkedResume)" @change="choose" />
      </el-form-item>
      <el-button type="primary" native-type="submit" :loading="busy" :disabled="!archive || !version.trim()">
        {{ resuming ? '继续上传' : '上传并导入' }}
      </el-button>
      <el-button v-if="resuming || linkedResume" :disabled="busy" @click="startNew">新建导入</el-button>
    </el-form>
    <p v-if="transferMessage" role="status">{{ transferMessage }}</p>
    <p v-if="transferError" class="error" role="alert">{{ transferError }}</p>

    <section aria-label="导入任务" class="jobs">
      <div class="jobs-heading"><h3>导入任务</h3><el-button link @click="refresh">刷新</el-button></div>
      <p v-if="listError" class="error" role="status">{{ listError }}</p>
      <el-empty v-else-if="!jobs.length" description="当前目录暂无导入任务" :image-size="52" />
      <article v-for="job in jobs" :key="job.id" class="job">
        <div class="job-title"><strong>{{ job.version }}</strong><span>{{ stateLabel[job.status] }}</span></div>
        <p v-if="job.fileCount || job.directoryCount">
          已校验 {{ job.completedCount }} / {{ job.fileCount }} 个文件 · {{ job.directoryCount }} 个目录
        </p>
        <p v-if="job.error" class="error">{{ job.error }}</p>
        <div class="actions">
          <el-button v-if="job.canUpload" link type="primary" :disabled="busy" @click="resume(job)">选择原 ZIP</el-button>
          <el-button v-if="job.retryable" link type="primary" :disabled="retrying === job.id" @click="retry(job)">重试后台处理</el-button>
          <el-button v-if="job.status === 'SUCCEEDED' && job.folderId" link type="primary" @click="emit('openFolder', job.folderId)">打开版本目录</el-button>
          <el-button v-if="job.status === 'SUCCEEDED' && job.manifestFileId" v-hasPermi="['aws:file:download']"
            link type="primary" @click="download(job.manifestFileId)">下载热更新 JSON</el-button>
        </div>
      </article>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { createSHA256 } from 'hash-wasm'
import { getFile } from '@/api/aws/file'
import { completeZipImport, listZipImports, retryZipImport, signZipPart, startZipImport, type SignedZipPart, type ZipImport, type ZipPart } from '@/api/aws/zipImport'
import { createFileOperationId } from '../createFileOperationId'

const props = defineProps<{ active: boolean; projectId: number; parentId: number; targetLabel: string; resumeZipId?: string }>()
const emit = defineEmits<{ completed: []; openFolder: [number]; resumeSelected: [string?] }>()
const stateLabel: Record<ZipImport['status'], string> = {
  UPLOADING: '等待 ZIP 上传完成', QUEUED: '等待后台处理', RUNNING: '正在解压和校验',
  RETRY: '等待后台重试', FAILED: '导入失败', SUCCEEDED: '已开放下载', EXPIRED: '上传已过期'
}
const version = ref('')
const archive = ref<File>()
const fileInput = ref<HTMLInputElement>()
const jobs = ref<ZipImport[]>([])
const busy = ref(false)
const transferMessage = ref('')
const transferError = ref('')
const listError = ref('')
const retrying = ref('')
const resuming = ref<ZipImport>()
const linkedResume = ref(props.resumeZipId)
let timer: ReturnType<typeof setTimeout> | undefined
let listing: AbortController | undefined
let transfer: AbortController | undefined
let pending: { id: string; version: string; file: File } | undefined

watch(() => props.active, open => {
  clearTimeout(timer)
  listing?.abort()
  if (open) void refresh()
}, { immediate: true })

onBeforeUnmount(() => {
  clearTimeout(timer)
  listing?.abort()
  transfer?.abort()
})

async function refresh() {
  if (!props.active) return
  clearTimeout(timer)
  listing?.abort()
  const controller = new AbortController()
  listing = controller
  try {
    const { data } = await listZipImports(props.projectId, props.parentId, controller.signal)
    if (controller.signal.aborted) return
    const previous = new Map(jobs.value.map(job => [job.id, job.status]))
    jobs.value = data
    listError.value = ''
    if (linkedResume.value) {
      const job = data.find(item => item.id === linkedResume.value)
      if (job?.canUpload) resume(job, false)
      else listError.value = '该 ZIP 任务当前不可续传，请查看任务状态'
    }
    if (data.some(job => job.status === 'SUCCEEDED' && previous.get(job.id) !== 'SUCCEEDED')) emit('completed')
  } catch {
    if (!controller.signal.aborted) listError.value = '暂时无法获取任务进度'
  } finally {
    if (!controller.signal.aborted && props.active) timer = setTimeout(refresh, 3000)
  }
}

function choose(event: Event) {
  archive.value = (event.target as HTMLInputElement).files?.[0]
  transferError.value = ''
}

function reset() {
  linkedResume.value = undefined
  resuming.value = undefined
  archive.value = undefined
  version.value = ''
  pending = undefined
  if (fileInput.value) fileInput.value.value = ''
}

function startNew() {
  reset()
  emit('resumeSelected')
}

function resume(job: ZipImport, chooseFile = true) {
  reset()
  resuming.value = job
  version.value = job.version
  emit('resumeSelected', job.id)
  if (chooseFile) fileInput.value?.click()
}

async function digest(file: File, signal: AbortSignal) {
  const sha = await createSHA256()
  const chunkBytes = 4 * 1024 * 1024
  for (let offset = 0; offset < file.size; offset += chunkBytes) {
    signal.throwIfAborted()
    sha.update(new Uint8Array(await file.slice(offset, offset + chunkBytes).arrayBuffer()))
    await new Promise<void>(resolve => setTimeout(resolve, 0))
  }
  return sha.digest()
}

async function sendPart(job: ZipImport, part: SignedZipPart, file: File, signal: AbortSignal): Promise<ZipPart> {
  const number = part.partNumber
  const offset = (number - 1) * job.partSizeBytes
  const body = file.slice(offset, offset + job.partSizeBytes)
  let signed: Omit<SignedZipPart, 'partNumber'> = part
  let expired = false
  for (let attempt = 1; ; attempt++) {
    try {
      if (expired || Date.parse(signed.expiresAt) <= Date.now()) {
        signed = (await signZipPart(job.id, number, signal)).data
        expired = false
      }
      const response = await fetch(signed.url, { method: 'PUT', body, signal })
      if (response.status === 403) {
        const detail = await response.text()
        expired = /<Code>(RequestExpired|ExpiredToken)<\/Code>|<Message>Request has expired\.?<\/Message>/i.test(detail)
      }
      const etag = response.headers.get('etag')
      if (!response.ok || !etag) throw new Error(`ZIP 分片 ${number} 上传失败或缺少 ETag`)
      return { partNumber: number, etag }
    } catch (error) {
      if (signal.aborted || attempt === 3) throw error
    }
  }
}

async function submit() {
  const file = archive.value
  const name = version.value.trim()
  if (!file || busy.value) return
  if (!file.name.toLowerCase().endsWith('.zip') || file.size < 1 || file.size > 256 * 1024 * 1024) {
    transferError.value = '请选择一个不超过 256 MiB 的 ZIP 压缩包'
    return
  }
  if (!/^[\da-z][\da-z._+-]{0,31}$/i.test(name) || name.endsWith('.')) {
    transferError.value = '版本目录名需以字母或数字开头，可使用点、下划线、加号和连字符'
    return
  }
  const controller = new AbortController()
  transfer = controller
  const signal = controller.signal
  if (!pending || pending.version !== name || pending.file !== file)
    pending = { id: resuming.value?.id ?? createFileOperationId(), version: name, file }
  busy.value = true
  transferError.value = ''
  transferMessage.value = '正在计算 ZIP 的 SHA-256'
  try {
    const sha256 = await digest(file, signal)
    signal.throwIfAborted()
    const { data: job } = await startZipImport({
      id: pending.id, projectId: props.projectId, parentId: props.parentId, version: name, sizeBytes: file.size, sha256
    })
    if (job.status === 'EXPIRED') throw new Error('原上传任务已过期，请新建导入')
    if (job.status === 'FAILED') throw new Error(job.error || '导入失败，请查看任务状态')
    if (job.status === 'UPLOADING') {
      const count = Math.ceil(file.size / job.partSizeBytes)
      const signed = new Map(job.uploadParts?.map(part => [part.partNumber, part]))
      const parts = new Map(job.uploadedParts?.map(part => [part.partNumber, part]))
      const missing: SignedZipPart[] = []
      for (let number = 1; number <= count; number++) {
        if (parts.has(number)) continue
        const part = signed.get(number)
        if (!part) throw new Error('ZIP 分片签名不完整，请重新继续上传')
        missing.push(part)
      }
      let next = 0
      transferMessage.value = `已上传 ${parts.size} / ${count} 个分片`
      const workers = Array.from({ length: Math.min(3, missing.length) }, async () => {
        while (next < missing.length && !signal.aborted) {
          try {
            const part = await sendPart(job, missing[next++], file, signal)
            parts.set(part.partNumber, part)
            transferMessage.value = `已上传 ${parts.size} / ${count} 个分片`
          } catch (failure) {
            controller.abort(failure)
            throw failure
          }
        }
      })
      await Promise.allSettled(workers)
      signal.throwIfAborted()
      transferMessage.value = '正在确认 ZIP 上传'
      await completeZipImport(job.id, sha256, [...parts.values()].sort((a, b) => a.partNumber - b.partNumber))
    }
    transferMessage.value = 'ZIP 已提交，可关闭窗口，后台将继续导入'
    reset()
    emit('resumeSelected')
  } catch (error) {
    transferMessage.value = ''
    transferError.value = error instanceof Error ? error.message : 'ZIP 上传未完成，请重试'
  } finally {
    busy.value = false
    await refresh()
  }
}

async function retry(job: ZipImport) {
  retrying.value = job.id
  try { await retryZipImport(job.id) } catch { /* Request errors are displayed by the API client. */ }
  finally {
    retrying.value = ''
    await refresh()
  }
}

async function download(id: number) {
  try {
    const { data } = await getFile(id)
    if (data.status === 'AVAILABLE' && data.downloadUrl) window.location.assign(data.downloadUrl)
  } catch { /* Request errors are displayed by the API client. */ }
}
</script>

<style scoped>
.target { color: #526581; margin: 0 0 20px; overflow-wrap: anywhere; }
.jobs { margin-top: 28px; }
.jobs-heading, .job-title { display: flex; justify-content: space-between; align-items: baseline; gap: 12px; }
.jobs-heading h3 { font-size: 15px; margin: 0; }
.job { padding: 12px 0; border-bottom: 1px solid #e6edf5; }
.job p { margin: 5px 0; font-size: 13px; }
.job-title span { color: #526581; font-size: 13px; }
.actions { display: flex; flex-wrap: wrap; gap: 8px; }
.actions :deep(.el-button + .el-button) { margin-left: 0; }
.error { color: #a32429; overflow-wrap: anywhere; }
</style>
