<script setup lang="ts">
import { getProjects } from '@/api/projects'
import { useTeamRead } from '@/composables/useTeamRead'
import { projectRoleLabels } from '@/types/project'
import ProjectReadError from './ProjectReadError.vue'

const {
  data: projects,
  loading,
  error,
  status,
  reload,
} = useTeamRead(() => 'projects', getProjects)
</script>
<template>
  <div class="page-heading">
    <div>
      <p class="eyebrow">团队项目</p>
      <h1>项目</h1>
      <p>查看团队项目，进入详情了解项目进展。</p>
    </div>
    <el-button :loading="loading" @click="reload">刷新列表</el-button>
  </div>
  <section v-if="loading" class="panel project-section" role="status" aria-label="正在加载项目">
    <el-skeleton :rows="5" animated />
    <p>正在加载项目…</p>
  </section>
  <ProjectReadError v-else-if="error" :status="status" :message="error" @retry="reload" />
  <section v-else-if="!projects?.length" class="panel"><el-empty description="暂无项目" /></section>
  <template v-else>
    <p class="project-count">共 {{ projects.length }} 个项目</p>
    <div class="project-grid">
      <RouterLink
        v-for="project in projects"
        :key="project.id"
        :to="{ name: 'project-overview', params: { projectId: project.id } }"
        class="panel project-card project-card-link"
      >
        <div class="project-card-top">
          <span class="project-icon">▣</span
          ><el-tag :type="project.status === 'ACTIVE' ? 'success' : 'info'">{{
            project.status === 'ACTIVE' ? '进行中' : '已归档'
          }}</el-tag>
        </div>
        <h2>{{ project.name }}</h2>
        <p>{{ project.description || '暂无项目描述' }}</p>
        <p>
          {{ project.memberCount }} 位成员 · 我的角色：{{
            projectRoleLabels[project.currentUserRole]
          }}
        </p>
        <div class="project-footer">
          <span>负责人 · {{ project.ownerDisplayName }}</span
          ><span>{{ project.updatedAt.slice(0, 10) }}</span>
        </div>
        <span class="project-enter">查看项目 →</span>
      </RouterLink>
    </div>
  </template>
</template>
