import { request } from './request'
import { unwrapTeamResult, type TeamResult } from './team-result'
import type { Project, ProjectMember } from '@/types/project'

function get<T>(path: string, signal?: AbortSignal) {
  return unwrapTeamResult(request.get<TeamResult<T>>(path, { signal }))
}
export const getProjects = (signal?: AbortSignal) => get<Project[]>('/projects', signal)
export const getProject = (id: number, signal?: AbortSignal) =>
  get<Project>(`/projects/${id}`, signal)
/** 有效项目成员；项目成员页与任务页共用同一份契约。 */
export const getProjectMembers = (projectId: number, signal?: AbortSignal) =>
  get<ProjectMember[]>(`/projects/${projectId}/members`, signal)
