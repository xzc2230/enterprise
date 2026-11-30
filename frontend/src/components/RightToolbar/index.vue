<template>
  <div class="right-toolbar">
    <el-button circle icon="Search" @click="emit('queryTable')" />
    <el-button circle icon="Refresh" @click="toggleSearch" />
  </div>
</template>

<script setup lang="ts">
const showSearch = defineModel<boolean>('showSearch', { default: true })

const emit = defineEmits<{
  queryTable: []
}>()

function toggleSearch() {
  showSearch.value = !showSearch.value
}
</script>

<style scoped>
.right-toolbar {
  float: right;
  display: flex;
  gap: 8px;
  margin-bottom: 8px;
}
</style>
