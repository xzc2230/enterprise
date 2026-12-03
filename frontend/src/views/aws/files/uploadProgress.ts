import type { AwsFileObject } from '@/types/aws'

export function canAbortTransfer(file: AwsFileObject) {
  return file.status === 'UPLOADING' && (!file.uploadProgress || file.uploadProgress.phase === 'UPLOADING')
}
export function uploadStatusText(file: AwsFileObject) {
  if (file.status !== 'UPLOADING') return { AVAILABLE: '可用', RECYCLED: '已回收', DELETING: '清理中', DELETED: '已删除', FAILED: '失败' }[file.status]
  return { UPLOADING: '上传中', CONFIRMING: '上传已完成 · 确认中', VERIFYING: '上传已完成 · 校验中', AVAILABLE: '可用', FAILED: '失败', ABORTING: '正在终止上传' }[file.uploadProgress?.phase || 'UPLOADING']
}
export function uploadProgressText(file: AwsFileObject, localElapsed = 0) {
  const progress = file.uploadProgress
  if (file.status === 'AVAILABLE' && progress) {
    const method = { S3_NATIVE: 'S3 原生摘要', STREAM_SHA256: '流式 SHA-256', S3_BATCH: 'Batch 校验' }[progress.method || 'S3_NATIVE']
    const label = progress.method ? method : '完整性校验'
    const verificationStart = Date.parse(progress.verificationStartedAt || '')
    const completedAt = Date.parse(progress.updatedAt || '')
    const verificationSeconds = Number.isFinite(verificationStart) && Number.isFinite(completedAt) && completedAt >= verificationStart ? (completedAt - verificationStart) / 1000 : undefined
    const totalSeconds = Number.isFinite(progress.elapsedSeconds) && progress.elapsedSeconds! >= 0 ? progress.elapsedSeconds : undefined
    const seconds = verificationSeconds ?? totalSeconds
    if (seconds === undefined) return `${label} · 校验通过`
    const duration = seconds < 1 ? '不足1秒' : `${Math.floor(seconds)}秒`
    return `${label} · ${verificationSeconds !== undefined ? '校验耗时' : '总耗时'}${duration}`
  }
  if (file.status === 'FAILED') return '上传或校验未完成，请重新上传；若重复失败，请联系管理员检查存储与校验任务'
  if (file.status !== 'UPLOADING') return uploadStatusText(file)
  const startedAt = Date.parse(progress?.verificationStartedAt || progress?.startedAt || '')
  const age = Number.isFinite(startedAt) ? Math.max(0, Math.floor((Date.now() - startedAt) / 1000)) : 0
  const elapsed = Math.max(localElapsed, age, Number.isFinite(progress?.elapsedSeconds) ? Math.max(0, progress!.elapsedSeconds!) : 0)
  const label = uploadStatusText(file)
  const verified = progress?.verifiedBytes
  const total = progress?.totalBytes
  const hasByteProgress = progress?.phase === 'VERIFYING' && progress.method === 'STREAM_SHA256'
    && Number.isSafeInteger(verified) && Number.isSafeInteger(total) && total! > 0
    && verified! >= 0 && verified! <= total! && total === file.sizeBytes
  const method = progress?.method === 'S3_BATCH' ? ' · 批量校验任务'
    : progress?.phase === 'VERIFYING' && progress.method === 'STREAM_SHA256'
      ? ` · 流式 SHA-256${hasByteProgress ? ` · ${Math.floor(verified! / total! * 100)}%` : ''}` : ''
  let hint = ''
  if (progress?.slow || elapsed >= 60) {
    if (progress?.phase === 'CONFIRMING' || progress?.phase === 'VERIFYING') hint = '；校验耗时较长，可稍后刷新文件列表；若持续未完成，请联系管理员检查校验任务'
    else if (progress?.phase === 'UPLOADING') hint = '；上传耗时较长，可检查浏览器网络与上传进度，或稍后刷新文件列表'
    else if (progress?.phase === 'ABORTING') hint = '；终止上传尚未确认，可稍后刷新文件列表；若持续未完成，请联系管理员'
    else hint = '；上传进度暂未确认，可检查浏览器网络与上传进度，或刷新文件列表查看'
  }
  const error = progress?.errorCode ? '；校验任务需要关注，请联系管理员检查任务状态' : ''
  return `${label}${method} · 已等待 ${Math.floor(elapsed)} 秒${hint}${error}`
}
