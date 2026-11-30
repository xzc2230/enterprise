<template>
  <div class="pagination-wrap">
    <el-pagination
      :current-page="page"
      :page-size="limit"
      :total="total"
      layout="total, sizes, prev, pager, next"
      @current-change="onPageChange"
      @size-change="onSizeChange"
    />
  </div>
</template>

<script setup lang="ts">
defineProps<{
  total: number
  page: number
  limit: number
}>()

const emit = defineEmits<{
  'update:page': [number]
  'update:limit': [number]
  pagination: []
}>()

function onPageChange(page: number) {
  emit('update:page', page)
  emit('pagination')
}

function onSizeChange(size: number) {
  emit('update:limit', size)
  emit('pagination')
}
</script>

<style scoped>
.pagination-wrap {
  margin-top: 16px;
  display: flex;
  justify-content: flex-end;
}
</style>
