export type TaskStatus = 'TODO' | 'IN_PROGRESS' | 'DONE'
export type TaskPriority = 'LOW' | 'MEDIUM' | 'HIGH'

/** 任务对象；字段与后端 `TaskVO` 一致。 */
export interface Task {
  id: number
  projectId: number
  title: string
  description: string | null
  creatorId: number
  creatorDisplayName: string
  assigneeId: number | null
  assigneeDisplayName: string | null
  status: TaskStatus
  priority: TaskPriority
  dueAt: string | null
  completedAt: string | null
  createdAt: string
  updatedAt: string
}

/** 统计与 `total` 一样按全部筛选条件在分页前计算，包含状态筛选。 */
export interface TaskStatistics {
  todo: number
  inProgress: number
  done: number
}

export interface TaskPage {
  records: Task[]
  page: number
  pageSize: number
  total: number
  statistics: TaskStatistics
}

export interface TaskQuery {
  status?: TaskStatus
  assigneeId?: number
  priority?: TaskPriority
  /** 无时区偏移的本地 ISO 时间，例如 `2026-12-01T00:00:00`。 */
  dueFrom?: string
  dueTo?: string
  page: number
  pageSize: number
}

/** 创建与编辑的请求体；`null` 表示清空描述、负责人或截止时间。 */
export interface TaskInput {
  title: string
  description: string | null
  assigneeId: number | null
  priority: TaskPriority
  dueAt: string | null
}

export const taskStatusLabels: Record<TaskStatus, string> = {
  TODO: '待办',
  IN_PROGRESS: '进行中',
  DONE: '已完成',
}

export const taskPriorityLabels: Record<TaskPriority, string> = {
  LOW: '低',
  MEDIUM: '中',
  HIGH: '高',
}
