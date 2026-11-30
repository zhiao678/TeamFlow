<script setup lang="ts">
import { getProjectMembers } from '@/api/projects'
import { useTeamRead } from '@/composables/useTeamRead'
import { projectRoleLabels, type Project } from '@/types/project'
import ProjectReadError from './ProjectReadError.vue'

const props = defineProps<{ project: Project }>()
const {
  data: members,
  loading,
  error,
  status,
  reload,
} = useTeamRead(
  () => String(props.project.id),
  (signal) => getProjectMembers(props.project.id, signal),
)
</script>
<template>
  <ProjectReadError v-if="error" :status="status" :message="error" @retry="reload" />
  <section v-else class="panel project-section">
    <h2>项目成员</h2>
    <div v-if="loading" role="status">
      <p>正在加载成员…</p>
      <el-skeleton :rows="3" animated />
    </div>
    <el-empty v-else-if="!members?.length" description="暂无有效成员" />
    <ul v-else class="project-members">
      <li v-for="member in members" :key="member.id" class="project-member">
        <el-avatar :src="member.avatarUrl || undefined" aria-hidden="true">{{
          member.displayName.slice(0, 1)
        }}</el-avatar>
        <div>
          <strong>{{ member.displayName }}</strong>
          <p>
            项目角色：{{ projectRoleLabels[member.projectRole] }} · 队伍角色：{{
              member.teamRole === 'LEADER'
                ? '队长'
                : member.teamRole === 'MEMBER'
                  ? '队员'
                  : member.teamRole || '未设置'
            }}
          </p>
          <small>加入时间 · {{ member.joinedAt.replace('T', ' ') }}</small>
        </div>
      </li>
    </ul>
  </section>
</template>
