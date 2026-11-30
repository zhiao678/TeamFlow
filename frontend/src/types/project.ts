export type ProjectRole = 'ADMIN' | 'MEMBER'

export const projectRoleLabels: Record<ProjectRole, string> = {
  ADMIN: '管理员',
  MEMBER: '普通成员',
}

export interface Project {
  recruitmentId: number
  recruitmentTitle: string
  memberCount: number
  currentUserRole: ProjectRole
  id: number
  name: string
  description: string | null
  ownerId: number
  ownerDisplayName: string
  status: 'ACTIVE' | 'ARCHIVED'
  createdAt: string
  updatedAt: string
}

/** 有效项目成员；`id` 是用户 ID，任务页用它作为负责人选项的值。 */
export interface ProjectMember {
  id: number
  displayName: string
  avatarUrl: string | null
  projectRole: ProjectRole
  teamRole: string | null
  joinedAt: string
}
