<template>
  <div class="app-container">
    <el-form v-show="showSearch" ref="queryRef" :model="queryParams" :inline="true" label-width="80px">
      <el-form-item label="商户号" prop="merchantNo">
        <el-input v-model="queryParams.merchantNo" placeholder="请输入商户号" clearable @keyup.enter="handleQuery" />
      </el-form-item>
      <el-form-item label="状态" prop="status">
        <el-select v-model="queryParams.status" placeholder="全部" clearable style="width: 120px">
          <el-option label="启用" :value="1" />
          <el-option label="停用" :value="0" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" icon="Search" @click="handleQuery">搜索</el-button>
        <el-button icon="Refresh" @click="resetQuery">重置</el-button>
      </el-form-item>
    </el-form>

    <el-row :gutter="10" class="mb8">
      <el-col :span="1.5">
        <el-button v-hasPermi="['version:merchant:add']" type="primary" plain icon="Plus" @click="handleAdd">新增</el-button>
      </el-col>
      <right-toolbar v-model:show-search="showSearch" @query-table="getList" />
    </el-row>

    <el-table v-loading="loading" :data="list">
      <el-table-column label="商户号" prop="merchantNo" min-width="120" />
      <el-table-column label="接口路径" prop="versionApiPath" min-width="160" />
      <el-table-column label="API基址" prop="apiBaseUrl" min-width="200" show-overflow-tooltip />
      <el-table-column label="完整地址" prop="fullApiUrl" min-width="260" show-overflow-tooltip />
      <el-table-column label="状态" prop="status" width="90">
        <template #default="{ row }">
          <el-tag :type="row.status === 1 ? 'success' : 'info'">{{ row.status === 1 ? '启用' : '停用' }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="更新时间" prop="updateTime" width="170" />
      <el-table-column label="操作" width="160" fixed="right">
        <template #default="{ row }">
          <el-button v-hasPermi="['version:merchant:edit']" link type="primary" @click="handleUpdate(row)">编辑</el-button>
          <el-button v-hasPermi="['version:merchant:remove']" link type="danger" @click="handleDelete(row)">删除</el-button>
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

    <el-dialog v-model="open" :title="title" width="560px" append-to-body>
      <el-form ref="formRef" :model="form" :rules="rules" label-width="100px">
        <el-form-item label="商户号" prop="merchantNo">
          <el-input v-model="form.merchantNo" placeholder="如 M10001" :disabled="!!form.id" />
        </el-form-item>
        <el-form-item label="接口路径" prop="versionApiPath">
          <el-input v-model="form.versionApiPath" placeholder="/api/v1/version" />
        </el-form-item>
        <el-form-item label="API基址" prop="apiBaseUrl">
          <el-input v-model="form.apiBaseUrl" placeholder="https://api.example.com" />
        </el-form-item>
        <el-form-item label="状态" prop="status">
          <el-radio-group v-model="form.status">
            <el-radio :value="1">启用</el-radio>
            <el-radio :value="0">停用</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="备注" prop="remark">
          <el-input v-model="form.remark" type="textarea" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="open = false">取消</el-button>
        <el-button type="primary" :loading="submitLoading" @click="submitForm">确定</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted } from 'vue'
import type { FormInstance, FormRules } from 'element-plus'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  listMerchant,
  addMerchant,
  updateMerchant,
  delMerchant,
  type VersionMerchant
} from '@/api/version/merchant'

const loading = ref(false)
const submitLoading = ref(false)
const showSearch = ref(true)
const open = ref(false)
const title = ref('')
const total = ref(0)
const list = ref<VersionMerchant[]>([])

const queryRef = ref<FormInstance>()
const formRef = ref<FormInstance>()

const queryParams = reactive({
  merchantNo: '',
  status: undefined as number | undefined,
  pageNum: 1,
  pageSize: 10
})

const defaultForm = (): VersionMerchant => ({
  merchantNo: '',
  versionApiPath: '/api/v1/version',
  apiBaseUrl: '',
  status: 1,
  remark: ''
})

const form = ref<VersionMerchant>(defaultForm())

const rules: FormRules = {
  merchantNo: [{ required: true, message: '商户号不能为空', trigger: 'blur' }],
  versionApiPath: [
    { required: true, message: '接口路径不能为空', trigger: 'blur' },
    { pattern: /^\//, message: '必须以 / 开头', trigger: 'blur' }
  ]
}

function getList() {
  loading.value = true
  listMerchant(queryParams)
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
  form.value = defaultForm()
  open.value = true
  title.value = '新增商户配置'
}

function handleUpdate(row: VersionMerchant) {
  form.value = { ...row }
  open.value = true
  title.value = '编辑商户配置'
}

function submitForm() {
  formRef.value?.validate(valid => {
    if (!valid) return
    submitLoading.value = true
    const req = form.value.id ? updateMerchant(form.value) : addMerchant(form.value)
    req
      .then(() => {
        ElMessage.success('保存成功')
        open.value = false
        getList()
      })
      .finally(() => {
        submitLoading.value = false
      })
  })
}

function handleDelete(row: VersionMerchant) {
  ElMessageBox.confirm(`确认删除商户「${row.merchantNo}」？`, '提示', { type: 'warning' })
    .then(() => delMerchant(row.id!))
    .then(() => {
      ElMessage.success('删除成功')
      getList()
    })
    .catch(() => {})
}

onMounted(() => {
  getList()
})
</script>
