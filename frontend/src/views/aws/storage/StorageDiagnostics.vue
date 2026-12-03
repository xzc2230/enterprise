<template>
  <div class="diagnostics">
    <div class="target"><strong>{{config.name}}</strong><code>{{config.bucket}}</code><small>{{config.region}} · 只读检查</small></div>
    <el-alert v-if="busy" title="正在检查 AWS 连接、身份与版本目录" description="最多约 45 秒。不会上传测试文件、创建 Batch 任务或删除对象，请勿重复点击。" type="info" :closable="false" show-icon />
    <el-alert v-else-if="error" title="本次诊断未完成" :description="error" type="error" :closable="false" show-icon />
    <template v-else-if="report">
      <el-alert :title="report.success?'只读检查通过':'只读检查未通过'" :type="report.success?'success':'error'" :closable="false" show-icon :description="report.success?'连接可达；上传、版本删除、校验角色与 CORS 尚未验证。':'请按失败步骤核对权限、目标资源和网络；后续未执行的步骤不会标为通过。'" />
      <article v-for="step in report.steps" :key="step.operation" class="diagnostic-step" :class="step.status.toLowerCase()">
        <div class="step-title"><h3>{{step.name}}</h3><el-tag :type="step.status==='PASSED'?'success':step.status==='FAILED'?'danger':'info'">{{step.status==='PASSED'?'通过':step.status==='FAILED'?'失败':'未执行'}}</el-tag></div>
        <dl><dt>AWS 操作</dt><dd><code>{{step.operation}}</code></dd><dt>对应 IAM Action</dt><dd><code>{{step.requiredActions.length?step.requiredActions.join('、'):'无需额外 IAM Allow'}}</code></dd><dt>目标资源</dt><dd><code>{{step.resource}}</code></dd><template v-if="step.errorCode"><dt>错误分类</dt><dd>{{step.errorCode}}</dd></template><template v-if="step.awsRequestId"><dt>AWS 请求编号</dt><dd><code>{{step.awsRequestId}}</code></dd></template><dt>耗时</dt><dd>{{step.elapsedMs}} ms</dd></dl><p>{{step.guidance}}</p>
      </article>
      <el-alert v-if="report.cleanupPending" title="仍有历史探针待清理" description="连接测试不会删除探针。历史清理可能需要 DeleteObjectVersion；请展开下方维护项查看说明并明确执行。" type="warning" :closable="false" />
      <el-collapse v-if="report.cleanupPending"><el-collapse-item title="历史探针维护（可能删除探针版本）" name="cleanup"><p>只处理服务端已记录的探针。需要版本枚举、对象校验、精确版本删除及分片清理权限；最终确认窗口结束前可能仍提示等待。</p><el-button type="warning" :loading="cleaning" @click="$emit('cleanup')">处理历史探针</el-button></el-collapse-item></el-collapse>
      <section class="not-tested"><h3>尚未验证的能力</h3><p>上传 / 下载、指定版本删除、Batch CreateJob / PassRole / 校验角色信任、桶保护规则、KMS 和浏览器 CORS。按权限指南配置后，上传小文件直到“可用”，再下载核对；不要仅凭本报告判断整条链路正常。</p></section>
    </template>
    <router-link :to="{path:'/aws/permissions',query:{configId:config.id}}" class="guide-link">查看此存储的 AWS 权限配置指南 →</router-link>
  </div>
</template>
<script setup lang="ts">
import type {AwsStorageConfig} from '@/types/aws'
import type {StorageDiagnosticsResult} from '@/api/aws/storage'
defineProps<{config:AwsStorageConfig;report?:StorageDiagnosticsResult;busy:boolean;error:string;cleaning:boolean}>()
defineEmits<{cleanup:[]}>()
</script>
<style scoped>
.target{display:flex;flex-direction:column;gap:8px;padding-bottom:20px}.target strong{font-size:20px}.target small{color:#64748b}.diagnostic-step{padding:18px;margin:16px 0;border:1px solid #dce4ef;border-left:4px solid #a4afbf;border-radius:6px}.diagnostic-step.passed{border-left-color:#16866b}.diagnostic-step.failed{border-left-color:#dc4848}.step-title{display:flex;justify-content:space-between;align-items:center;margin-bottom:14px}h3{margin:0;font-size:15px}dl{display:grid;grid-template-columns:120px minmax(0,1fr);gap:10px;font-size:12px}dt{color:#64748b}dd{margin:0;overflow-wrap:anywhere}code{font-family:Consolas,monospace}p{font-size:13px;color:#5a6d83;line-height:1.8}.guide-link{display:block;margin:22px 0;color:#2563eb;text-decoration:none;font-weight:600;font-size:14px}.not-tested{margin-top:22px;padding:16px;background:#f3f6fa;border-radius:6px}.el-alert{margin-bottom:14px}
</style>
