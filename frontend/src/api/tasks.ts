import axios from 'axios'
import { request } from './request'
import type { Task, TaskInput, TaskPage, TaskQuery, TaskStatus } from '@/types/task'

interface Result<T> {
  code: number
  message: string
  data: T
}

class TaskRequestError extends Error {
  constructor(
    message: string,
    public status?: number,
  ) {
    super(message)
  }
}

function httpStatus(error: unknown) {
  if (error instanceof TaskRequestError) return error.status
  if (axios.isAxiosError(error)) return error.response?.status
  return undefined
}

export function taskErrorMessage(error: unknown) {
  const status = httpStatus(error)
  if (status === 400) return '提交内容不符合要求，请检查标题、优先级或指派对象是否仍有效。'
  if (status === 401) return '登录状态已失效，请重新登录后再操作。'
  if (status === 403)
    return '无权操作：只有项目管理员可以管理任务，普通成员只能修改自己的任务状态。'
  if (status === 404) return '项目或任务已不存在，可能已被删除或你已不再拥有访问权限。'
  if (status === 500) return '服务端处理失败，请稍后重试。'
  return '操作失败，请检查网络或后端服务后重试。'
}

export const taskErrorStatus = httpStatus

async function unwrap<T>(call: Promise<{ data: Result<T> }>) {
  const { data } = await call
  if (data.code !== 0) {
    throw new TaskRequestError(data.message || '请求失败', Math.floor(data.code / 100))
  }
  return data.data
}

export function getProjectTasks(projectId: number, query: TaskQuery, signal?: AbortSignal) {
  return unwrap<TaskPage>(
    request.get<Result<TaskPage>>(`/projects/${projectId}/tasks`, { params: query, signal }),
  )
}

export function createTask(projectId: number, input: TaskInput) {
  return unwrap<Task>(request.post<Result<Task>>(`/projects/${projectId}/tasks`, input))
}

/**
 * PATCH 用“字段是否出现”区分保留与清空：这里显式提交全部字段，
 * 因此 `description`、`assigneeId`、`dueAt` 传 `null` 表示清空。
 */
export function updateTask(id: number, input: TaskInput) {
  return unwrap<Task>(request.patch<Result<Task>>(`/tasks/${id}`, input))
}

export function updateTaskStatus(id: number, status: TaskStatus) {
  return unwrap<Task>(request.patch<Result<Task>>(`/tasks/${id}/status`, { status }))
}

export function deleteTask(id: number) {
  return unwrap<null>(request.delete<Result<null>>(`/tasks/${id}`))
}
