<template>
  <div class="app-container">
    <el-form v-show="showSearch" ref="queryRef" :model="queryParams" :inline="true" label-width="68px">
      <el-form-item label="商户号" prop="merchantNo">
        <el-select v-model="queryParams.merchantNo" clearable filterable placeholder="全部" style="width: 140px">
          <el-option v-for="m in merchantOptions" :key="m" :label="m" :value="m" />
        </el-select>
      </el-form-item>
      <el-form-item label="平台" prop="platform">
        <el-select v-model="queryParams.platform" clearable style="width: 120px">
          <el-option label="android" value="android" />
          <el-option label="ios" value="ios" />
        </el-select>
      </el-form-item>
      <el-form-item label="渠道" prop="channel">
        <el-input v-model="queryParams.channel" clearable placeholder="official" style="width: 120px" />
      </el-form-item>
      <el-form-item label="类型" prop="configType">
        <el-select v-model="queryParams.configType" clearable style="width: 120px">
          <el-option label="整包" value="package" />
          <el-option label="热更" value="hot" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态" prop="status">
        <el-select v-model="queryParams.status" clearable style="width: 120px">
          <el-option label="草稿" value="draft" />
          <el-option label="已发布" value="published" />
          <el-option label="已下线" value="offline" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" icon="Search" @click="handleQuery">搜索</el-button>
        <el-button icon="Refresh" @click="resetQuery">重置</el-button>
      </el-form-item>
    </el-form>

    <el-row :gutter="10" class="mb8">
      <el-col :span="1.5">
        <el-button v-hasPermi="['version:config:add']" type="primary" plain icon="Plus" @click="handleAdd">新增</el-button>
      </el-col>
      <right-toolbar v-model:show-search="showSearch" @query-table="getList" />
    </el-row>

    <el-table v-loading="loading" :data="list">
      <el-table-column label="商户号" prop="merchantNo" width="110" />
      <el-table-column label="平台" prop="platform" width="90" />
      <el-table-column label="渠道" prop="channel" width="100" />
      <el-table-column label="类型" prop="configType" width="90">
        <template #default="{ row }">
          <el-tag :type="row.configType === 'package' ? 'primary' : 'warning'">
            {{ row.configType === 'package' ? '整包' : '热更' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="版本号" prop="version" width="100" />
      <el-table-column label="最低版本" prop="minVersion" width="100" />
      <el-table-column label="强制" prop="forceUpdate" width="70">
        <template #default="{ row }">{{ row.forceUpdate ? '是' : '否' }}</template>
      </el-table-column>
      <el-table-column label="地址" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          {{ row.configType === 'hot' ? row.manifestUrl : row.downloadUrl }}
        </template>
      </el-table-column>
      <el-table-column label="状态" prop="status" width="90">
        <template #default="{ row }">
          <el-tag :type="statusTagType(row.status)">{{ statusLabel(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="发布时间" prop="publishTime" width="170" />
      <el-table-column label="操作" width="220" fixed="right">
        <template #default="{ row }">
          <el-button v-hasPermi="['version:config:edit']" link type="primary" @click="handleEdit(row)">编辑</el-button>
          <el-button
            v-if="row.status === 'draft'"
            v-hasPermi="['version:config:publish']"
            link
            type="success"
            @click="handlePublish(row)"
          >发布</el-button>
          <el-button v-hasPermi="['version:config:add']" link type="warning" @click="handleCopy(row)">复制</el-button>
          <el-button
            v-if="row.status === 'draft'"
            v-hasPermi="['version:config:remove']"
            link
            type="danger"
            @click="handleDelete(row)"
          >删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <pagination
      v-show="total > 0"
      v-model:page="queryParams.pageNum"
      v-model:limit="queryParams.pageSize"
      :total="total"
      @pagination="getList"
    />

    <ConfigForm ref="configFormRef" :merchant-options="merchantOptions" @success="getList" />
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted } from 'vue'
import type { FormInstance } from 'element-plus'
import { ElMessage, ElMessageBox } from 'element-plus'
import ConfigForm from './components/ConfigForm.vue'
import { listMerchant } from '@/api/version/merchant'
import {
  listConfig,
  publishConfig,
  copyConfig,
  delConfig,
  getConfig,
  type VersionConfig,
  type ConfigStatus
} from '@/api/version/config'

const loading = ref(false)
const showSearch = ref(true)
const total = ref(0)
const list = ref<VersionConfig[]>([])
const merchantOptions = ref<string[]>([])

const queryRef = ref<FormInstance>()
const configFormRef = ref<InstanceType<typeof ConfigForm>>()

const queryParams = reactive({
  merchantNo: '',
  platform: '',
  channel: '',
  configType: '' as '' | 'package' | 'hot',
  status: '' as '' | ConfigStatus,
  pageNum: 1,
  pageSize: 10
})

function statusLabel(status?: string) {
  const map: Record<string, string> = { draft: '草稿', published: '已发布', offline: '已下线' }
  return status ? map[status] || status : ''
}

function statusTagType(status?: string) {
  if (status === 'published') return 'success'
  if (status === 'offline') return 'warning'
  return 'info'
}

function loadMerchants() {
  listMerchant({ pageNum: 1, pageSize: 500 }).then(res => {
    merchantOptions.value = (res.rows || []).map((m: { merchantNo: string }) => m.merchantNo)
  })
}

function getList() {
  loading.value = true
  listConfig(queryParams)
    .then(res => {
      list.value = res.rows || []
      total.value = res.total || 0
    })
    .finally(() => {
      loading.value = false
    })
}

function handleQuery() {
  queryParams.pageNum = 1
  getList()
}

function resetQuery() {
  queryRef.value?.resetFields()
  handleQuery()
}

function handleAdd() {
  configFormRef.value?.open()
}

function handleEdit(row: VersionConfig) {
  getConfig(row.id!).then(res => {
    configFormRef.value?.open(res.data)
  })
}

function handlePublish(row: VersionConfig) {
  ElMessageBox.confirm('确认发布？同渠道已发布版本将自动下线', '提示', { type: 'warning' })
    .then(() => publishConfig(row.id!))
    .then(() => {
      ElMessage.success('发布成功')
      getList()
    })
    .catch(() => {})
}

function handleCopy(row: VersionConfig) {
  copyConfig(row.id!).then(res => {
    ElMessage.success('已复制为草稿')
    getConfig(res.data).then(r => {
      configFormRef.value?.open(r.data)
    })
  })
}

function handleDelete(row: VersionConfig) {
  ElMessageBox.confirm('确认删除该草稿？', '提示', { type: 'warning' })
    .then(() => delConfig(row.id!))
    .then(() => {
      ElMessage.success('删除成功')
      getList()
    })
    .catch(() => {})
}

onMounted(() => {
  loadMerchants()
  getList()
})
</script>
