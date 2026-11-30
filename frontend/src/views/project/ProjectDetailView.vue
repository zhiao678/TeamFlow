<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { getProject } from '@/api/projects'
import { useTeamRead } from '@/composables/useTeamRead'
import ProjectReadError from './ProjectReadError.vue'

const route = useRoute()
const projectId = computed(() => String(route.params.projectId ?? ''))
const validId = computed(
  () =>
    /^\d+$/.test(projectId.value) &&
    Number.isSafeInteger(Number(projectId.value)) &&
    Number(projectId.value) > 0,
)
const {
  data: project,
  loading,
  error,
  status,
  reload,
} = useTeamRead(
  () => projectId.value,
  async (signal) => (validId.value ? getProject(Number(projectId.value), signal) : undefined),
)
const tabs = [
  { name: 'project-overview', label: '概览' },
  { name: 'project-members', label: '成员' },
  { name: 'project-tasks', label: '任务' },
]
</script>
<template>
  <RouterLink to="/projects" class="project-back">← 返回项目列表</RouterLink>
  <section v-if="!validId" class="panel project-section" role="alert">
    <h1>项目编号无效</h1>
    <p>请返回项目列表重新选择。</p>
  </section>
  <section
    v-else-if="loading"
    class="panel project-section"
    role="status"
    aria-label="正在加载项目详情"
  >
    <el-skeleton :rows="6" animated />
    <p>正在加载项目详情…</p>
  </section>
  <ProjectReadError v-else-if="error" :status="status" :message="error" @retry="reload" />
  <template v-else-if="project">
    <div class="page-heading">
      <div>
        <p class="eyebrow">项目详情</p>
        <h1>{{ project.name }}</h1>
        <p>负责人 · {{ project.ownerDisplayName }}</p>
      </div>
      <div class="project-head-actions">
        <el-button @click="reload">刷新项目</el-button>
        <el-tag :type="project.status === 'ACTIVE' ? 'success' : 'info'">{{
          project.status === 'ACTIVE' ? '进行中' : '已归档'
        }}</el-tag>
      </div>
    </div>
    <nav class="project-tabs" aria-label="项目导航">
      <RouterLink
        v-for="tab in tabs"
        :key="tab.name"
        :to="{ name: tab.name, params: { projectId: project.id } }"
        >{{ tab.label }}</RouterLink
      >
    </nav>
    <RouterView v-slot="{ Component }"
      ><component :is="Component" :key="project.id" :project="project"
    /></RouterView>
  </template>
</template>
