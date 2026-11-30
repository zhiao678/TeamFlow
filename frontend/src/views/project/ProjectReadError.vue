<script setup lang="ts">
defineProps<{ status?: number; message: string }>()
defineEmits<{ retry: [] }>()
</script>
<template>
  <section class="panel project-section" role="alert">
    <template v-if="status === 403">
      <h2>无权访问项目</h2>
      <p>当前账号没有访问权限，项目成员资格可能已变更。</p>
    </template>
    <template v-else-if="status === 404">
      <h2>找不到项目</h2>
      <p>项目可能已失效，请返回项目列表重新选择。</p>
    </template>
    <template v-else>
      <h2>加载失败</h2>
      <p>{{ message }}</p>
      <el-button type="primary" @click="$emit('retry')">重新加载</el-button>
    </template>
  </section>
</template>
