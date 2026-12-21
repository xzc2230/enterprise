<template>
  <aside class="detail-pane">
    <template v-if="file">
      <div class="detail-title"><span class="kind">对象证据</span><h3>{{file.displayName}}</h3><el-tag size="small" :type="file.status==='AVAILABLE'?'success':'warning'">{{uploadStatusText(file)}}</el-tag></div>
      <div class="evidence-rail">
        <section><i/><label>对象状态</label><strong>{{uploadStatusText(file)}}</strong><small>{{formatSize(file.sizeBytes)}} · {{file.contentType||'类型未知'}}</small></section>
        <section v-if="file.uploadProgress"><i/><label>上传进度</label><strong>{{uploadProgressText(file)}}</strong></section>
        <section><i/><label>存储来源</label><strong>{{file.region}}</strong><small>{{file.bucket}}</small><small>配置 #{{file.storageConfigId}}</small></section>
        <section><i/><label>完整性</label><strong>SHA-256</strong><code>{{file.sha256||'待生成'}}</code><small v-if="file.objectVersionId">Version {{file.objectVersionId}}</small></section>
        <section><i/><label>发布引用</label><strong>{{file.references.length}} 个发布单</strong><router-link v-for="ref in file.references" :key="`${ref.releaseId}-${ref.fileRole}`" class="reference" :to="{name:'VersionConfig',query:{projectId:file.projectId,releaseId:ref.releaseId}}">{{ref.releaseNo}} · {{ref.fileRole}}</router-link><small v-if="!file.references.length">当前未被发布单引用</small></section>
        <section><i/><label>用量与成本</label><template v-if="bill"><strong>{{bill.currency}} {{bill.totalAmount}}</strong><small>{{bill.periodStart}} 至 {{bill.periodEnd}} · {{bill.estimate?'估算':'结算'}}</small><small>存储 {{bill.storageAmount}} · 请求 {{bill.requestAmount}} · 下载 {{bill.transferAmount}}</small><small>{{bill.disclaimer}}</small></template><template v-else><strong>暂无月度估算</strong><small>{{canViewBill?'该项目尚未生成月账单。':'需要账单查看权限。'}}</small></template></section>
      </div>
      <div class="detail-actions"><el-button v-if="file.status==='FAILED'&&file.failureKind==='UPLOAD'" v-hasPermi="['aws:file:upload']" type="primary" @click="$emit('retry',file)">重新上传</el-button><el-button v-if="file.status==='AVAILABLE'&&file.contentType?.startsWith('image/')" v-hasPermi="['aws:file:upload']" type="primary" :disabled="file.references.length>0" @click="$emit('replace',file)">更新图片</el-button><el-button v-if="file.downloadUrl&&file.status==='AVAILABLE'" v-hasPermi="['aws:file:download']" type="primary" @click="download">下载</el-button><el-button v-hasPermi="['aws:file:move']" @click="$emit('rename',file)">重命名</el-button><el-button v-if="file.status==='AVAILABLE'" v-hasPermi="['aws:file:move']" @click="$emit('move',file)">移动</el-button><el-button v-if="file.status==='FAILED'&&file.failureKind==='UPLOAD'" v-hasPermi="['aws:file:remove']" type="danger" @click="$emit('dismiss',file)">移除失败记录</el-button><el-button v-if="file.status==='AVAILABLE'" v-hasPermi="['aws:file:remove']" type="danger" plain :disabled="file.references.length>0" @click="$emit('recycle',file)">移入回收站</el-button></div>
    </template>
    <el-empty v-else description="选择一个文件查看存储证据" />
  </aside>
</template>
<script setup lang="ts">
import { uploadStatusText, uploadProgressText } from '../uploadProgress'
import type { AwsBillSummary, AwsFileDetail } from '@/types/aws'
const props=defineProps<{file?:AwsFileDetail;bill?:AwsBillSummary;canViewBill?:boolean}>()
defineEmits<{rename:[AwsFileDetail];move:[AwsFileDetail];recycle:[AwsFileDetail];retry:[AwsFileDetail];replace:[AwsFileDetail];dismiss:[AwsFileDetail]}>()
function download(){if(props.file?.downloadUrl)window.location.assign(props.file.downloadUrl)}
function formatSize(n:number|null){if(n==null)return'—';return n<1048576?`${(n/1024).toFixed(1)} KB`:`${(n/1048576).toFixed(1)} MB`}
</script>
<style scoped>
.detail-pane{height:100%;overflow:auto;background:#fbfcfe;border-left:1px solid #dce4ef;padding:20px;box-sizing:border-box}.detail-title .kind{font-size:10px;font-weight:800;letter-spacing:.14em;color:#2563eb}.detail-title h3{margin:6px 0 8px;color:#14213d;word-break:break-all}.evidence-rail{position:relative;margin:26px 0 18px;padding-left:22px;border-left:2px solid #dce4ef}.evidence-rail section{position:relative;padding:0 0 24px 8px}.evidence-rail i{position:absolute;left:-29px;top:2px;width:10px;height:10px;border-radius:50%;background:#fff;border:3px solid #0f766e}.evidence-rail label,.evidence-rail strong,.evidence-rail small,.evidence-rail code{display:block}.evidence-rail label{font-size:10px;color:#64748b;letter-spacing:.08em;margin-bottom:5px}.evidence-rail strong{font-size:13px;color:#1e293b}.evidence-rail small{color:#718096;margin-top:4px;line-height:1.45}.evidence-rail code{font-size:10px;color:#475569;word-break:break-all;margin-top:5px}.reference{border:0;background:#e9f0fb;color:#1d4ed8;margin:5px 4px 0 0;padding:4px 6px;border-radius:4px}.detail-actions{display:flex;gap:8px;flex-wrap:wrap}
</style>
