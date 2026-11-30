<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useAuthStore } from '@/stores/auth'
import { getProjectMembers } from '@/api/projects'
import {
  createTask,
  deleteTask,
  getProjectTasks,
  taskErrorMessage,
  taskErrorStatus,
  updateTask,
  updateTaskStatus,
} from '@/api/tasks'
import { taskPriorityLabels, taskStatusLabels } from '@/types/task'
import type { Project, ProjectMember } from '@/types/project'
import type { Task, TaskInput, TaskPage, TaskPriority, TaskStatus } from '@/types/task'

const props = defineProps<{ project: Project }>()
const auth = useAuthStore()

const page = ref<TaskPage | null>(null)
const loading = ref(true)
const error = ref('')
const errorStatus = ref<number>()
let controller: AbortController | undefined

const members = ref<ProjectMember[]>([])
const membersLoading = ref(true)
const membersError = ref('')
let membersController: AbortController | undefined

const filters = reactive({
  status: '' as '' | TaskStatus,
  assigneeId: '',
  priority: '' as '' | TaskPriority,
  dueFrom: '',
  dueTo: '',
})
const pageNumber = ref(1)
const pageSize = 20
const nonce = ref(0)

const myRole = computed(() => members.value.find((row) => row.id === auth.user?.id)?.projectRole)
const isAdmin = computed(() => myRole.value === 'ADMIN')
const totalPages = computed(() =>
  page.value ? Math.max(1, Math.ceil(page.value.total / page.value.pageSize)) : 1,
)

const queryKey = computed(() =>
  [
    props.project.id,
    pageNumber.value,
    nonce.value,
    filters.status,
    filters.assigneeId,
    filters.priority,
    filters.dueFrom,
    filters.dueTo,
  ].join('|'),
)

async function loadMembers() {
  membersController?.abort()
  const current = new AbortController()
  membersController = current
  membersLoading.value = true
  membersError.value = ''
  try {
    const rows = await getProjectMembers(props.project.id, current.signal)
    if (!current.signal.aborted) members.value = rows
  } catch (cause) {
    if (!current.signal.aborted) membersError.value = taskErrorMessage(cause)
  } finally {
    if (!current.signal.aborted) membersLoading.value = false
  }
}

async function loadTasks() {
  controller?.abort()
  const current = new AbortController()
  controller = current
  loading.value = true
  error.value = ''
  errorStatus.value = undefined
  try {
    const result = await getProjectTasks(
      props.project.id,
      {
        page: pageNumber.value,
        pageSize,
        ...(filters.status ? { status: filters.status } : {}),
        ...(filters.assigneeId ? { assigneeId: Number(filters.assigneeId) } : {}),
        ...(filters.priority ? { priority: filters.priority } : {}),
        ...(filters.dueFrom ? { dueFrom: `${filters.dueFrom}T00:00:00` } : {}),
        ...(filters.dueTo ? { dueTo: `${filters.dueTo}T23:59:59` } : {}),
      },
      current.signal,
    )
    if (current.signal.aborted) return
    const lastPage = Math.max(1, Math.ceil(result.total / result.pageSize))
    // 删除最后一页最后一条后回到仍有效的页码，避免停在空页。
    if (result.page > lastPage) {
      pageNumber.value = lastPage
      return
    }
    page.value = result
  } catch (cause) {
    if (!current.signal.aborted) {
      error.value = taskErrorMessage(cause)
      errorStatus.value = taskErrorStatus(cause)
    }
  } finally {
    if (!current.signal.aborted) loading.value = false
  }
}

watch(queryKey, loadTasks, { immediate: true })
watch(
  () => props.project.id,
  () => {
    pageNumber.value = 1
    void loadMembers()
  },
  { immediate: true },
)
onBeforeUnmount(() => {
  controller?.abort()
  membersController?.abort()
})

function applyFilters() {
  if (pageNumber.value !== 1) pageNumber.value = 1
  else nonce.value++
}

function clearFilters() {
  filters.status = ''
  filters.assigneeId = ''
  filters.priority = ''
  filters.dueFrom = ''
  filters.dueTo = ''
  applyFilters()
}

const canChangeStatus = (task: Task) =>
  isAdmin.value || (task.assigneeId !== null && task.assigneeId === auth.user?.id)

const formOpen = ref(false)
const editing = ref<Task | null>(null)
const submitting = ref(false)
const formError = ref('')
const form = reactive({
  title: '',
  description: '',
  assigneeId: '',
  priority: 'MEDIUM' as TaskPriority,
  dueAt: '',
})

function resetForm(task?: Task) {
  editing.value = task ?? null
  form.title = task?.title ?? ''
  form.description = task?.description ?? ''
  form.assigneeId = task?.assigneeId ? String(task.assigneeId) : ''
  form.priority = task?.priority ?? 'MEDIUM'
  form.dueAt = task?.dueAt ? task.dueAt.slice(0, 16) : ''
  formError.value = ''
  formOpen.value = true
}

function closeForm() {
  if (submitting.value) return
  formOpen.value = false
  editing.value = null
  formError.value = ''
}

function toInput(): TaskInput {
  const dueAt = form.dueAt ? (form.dueAt.length === 16 ? `${form.dueAt}:00` : form.dueAt) : null
  return {
    title: form.title.trim(),
    description: form.description.trim() || null,
    assigneeId: form.assigneeId ? Number(form.assigneeId) : null,
    priority: form.priority,
    dueAt,
  }
}

async function submitForm() {
  if (submitting.value) return
  formError.value = ''
  if (!form.title.trim()) {
    formError.value = '请填写任务标题。'
    return
  }
  submitting.value = true
  try {
    const input = toInput()
    if (editing.value) await updateTask(editing.value.id, input)
    else await createTask(props.project.id, input)
    formOpen.value = false
    editing.value = null
    await loadTasks()
  } catch (cause) {
    formError.value = taskErrorMessage(cause)
  } finally {
    submitting.value = false
  }
}

const confirmDelete = ref<Task | null>(null)
const removingId = ref(0)

async function removeTask(task: Task) {
  if (removingId.value) return
  removingId.value = task.id
  error.value = ''
  try {
    await deleteTask(task.id)
    confirmDelete.value = null
    if (page.value && page.value.records.length === 1 && pageNumber.value > 1) {
      pageNumber.value -= 1
    } else {
      await loadTasks()
    }
  } catch (cause) {
    error.value = taskErrorMessage(cause)
    errorStatus.value = taskErrorStatus(cause)
  } finally {
    removingId.value = 0
  }
}

const statusBusyId = ref(0)

async function changeStatus(task: Task, status: TaskStatus) {
  if (statusBusyId.value || status === task.status) return
  statusBusyId.value = task.id
  error.value = ''
  try {
    const updated = await updateTaskStatus(task.id, status)
    if (page.value) {
      page.value = {
        ...page.value,
        records: page.value.records.map((row) => (row.id === updated.id ? updated : row)),
      }
    }
    await loadTasks()
  } catch (cause) {
    error.value = taskErrorMessage(cause)
    errorStatus.value = taskErrorStatus(cause)
  } finally {
    statusBusyId.value = 0
  }
}

function displayDate(value: string | null) {
  return value ? value.replace('T', ' ').slice(0, 16) : '未设置'
}
</script>

<template>
  <section class="panel project-section task-page">
    <header class="task-head">
      <div>
        <h2>项目任务</h2>
        <p class="task-summary" v-if="page">
          共 {{ page.total }} 条 · 待办 {{ page.statistics.todo }} · 进行中
          {{ page.statistics.inProgress }} · 已完成 {{ page.statistics.done }}
        </p>
      </div>
      <div class="task-head-actions">
        <button v-if="isAdmin" type="button" class="task-primary" @click="resetForm()">
          新建任务
        </button>
        <button type="button" :disabled="loading" @click="loadTasks">刷新</button>
      </div>
    </header>

    <p v-if="membersError" class="task-error" role="alert">
      {{ membersError }}
      <button type="button" @click="loadMembers">重试成员列表</button>
    </p>

    <form class="task-filters" @submit.prevent="applyFilters">
      <label>
        状态
        <select v-model="filters.status">
          <option value="">全部</option>
          <option v-for="(label, value) in taskStatusLabels" :key="value" :value="value">
            {{ label }}
          </option>
        </select>
      </label>
      <label>
        负责人
        <select v-model="filters.assigneeId" :disabled="membersLoading || !!membersError">
          <option value="">全部</option>
          <option v-for="member in members" :key="member.id" :value="String(member.id)">
            {{ member.displayName }}
          </option>
        </select>
      </label>
      <label>
        优先级
        <select v-model="filters.priority">
          <option value="">全部</option>
          <option v-for="(label, value) in taskPriorityLabels" :key="value" :value="value">
            {{ label }}
          </option>
        </select>
      </label>
      <label>
        截止不早于
        <input v-model="filters.dueFrom" type="date" />
      </label>
      <label>
        截止不晚于
        <input v-model="filters.dueTo" type="date" />
      </label>
      <div class="task-filter-actions">
        <button type="submit" class="task-primary">筛选</button>
        <button type="button" @click="clearFilters">清除条件</button>
      </div>
    </form>

    <section v-if="formOpen" class="task-form" aria-label="任务表单">
      <h3>{{ editing ? '编辑任务' : '新建任务' }}</h3>
      <label>
        标题 <span class="task-required">*</span>
        <input v-model="form.title" maxlength="150" placeholder="例如：完成登录页联调" />
      </label>
      <label>
        描述
        <textarea v-model="form.description" rows="3" maxlength="2000"></textarea>
      </label>
      <label>
        负责人
        <select v-model="form.assigneeId" :disabled="membersLoading || !!membersError">
          <option value="">未指派</option>
          <option v-for="member in members" :key="member.id" :value="String(member.id)">
            {{ member.displayName }}
          </option>
        </select>
      </label>
      <label>
        优先级
        <select v-model="form.priority">
          <option v-for="(label, value) in taskPriorityLabels" :key="value" :value="value">
            {{ label }}
          </option>
        </select>
      </label>
      <label>
        截止时间
        <input v-model="form.dueAt" type="datetime-local" step="1" />
      </label>
      <p v-if="formError" class="task-error" role="alert">{{ formError }}</p>
      <div class="task-filter-actions">
        <button type="button" class="task-primary" :disabled="submitting" @click="submitForm">
          {{ submitting ? '保存中…' : '保存' }}
        </button>
        <button type="button" :disabled="submitting" @click="closeForm">取消</button>
      </div>
    </section>

    <p v-if="loading" role="status">正在加载任务…</p>
    <section v-else-if="error" class="task-error-panel" role="alert">
      <p>{{ error }}</p>
      <button v-if="errorStatus !== 403 && errorStatus !== 404" type="button" @click="loadTasks">
        重试
      </button>
    </section>

    <template v-else-if="page">
      <div v-if="!page.records.length" class="task-empty">
        <h3>还没有任务</h3>
        <p v-if="isAdmin">创建第一个任务并指派给项目成员。</p>
        <p v-else>当前筛选条件下没有任务，或还没有分配给你的任务。</p>
        <button v-if="isAdmin" type="button" class="task-primary" @click="resetForm()">
          新建任务
        </button>
      </div>

      <ul v-else class="task-list">
        <li v-for="task in page.records" :key="task.id" class="task-row">
          <div class="task-main">
            <div class="task-title-line">
              <h3>{{ task.title }}</h3>
              <span class="task-badge" :data-status="task.status">
                {{ taskStatusLabels[task.status] }}
              </span>
              <span class="task-badge" :data-priority="task.priority">
                {{ taskPriorityLabels[task.priority] }}
              </span>
            </div>
            <p v-if="task.description" class="task-description">{{ task.description }}</p>
            <p class="task-meta">
              负责人：{{ task.assigneeDisplayName || '未指派' }} · 截止：{{
                displayDate(task.dueAt)
              }}
              <template v-if="task.completedAt">
                · 完成于 {{ displayDate(task.completedAt) }}</template
              >
            </p>
          </div>

          <div class="task-actions">
            <label v-if="canChangeStatus(task)" class="task-status-select">
              状态
              <select
                :value="task.status"
                :disabled="statusBusyId === task.id"
                @change="
                  changeStatus(task, ($event.target as HTMLSelectElement).value as TaskStatus)
                "
              >
                <option v-for="(label, value) in taskStatusLabels" :key="value" :value="value">
                  {{ label }}
                </option>
              </select>
            </label>
            <template v-if="isAdmin">
              <button type="button" :disabled="!!removingId" @click="resetForm(task)">编辑</button>
              <button
                type="button"
                class="task-danger"
                :disabled="!!removingId"
                @click="confirmDelete = task"
              >
                删除
              </button>
            </template>
          </div>

          <div
            v-if="confirmDelete?.id === task.id"
            class="task-confirm"
            role="group"
            aria-label="确认删除任务"
          >
            <p>删除《{{ task.title }}》后不可恢复，确定删除吗？</p>
            <div class="task-filter-actions">
              <button
                type="button"
                class="task-danger"
                :disabled="!!removingId"
                @click="removeTask(task)"
              >
                确认删除
              </button>
              <button type="button" :disabled="!!removingId" @click="confirmDelete = null">
                取消
              </button>
            </div>
          </div>
        </li>
      </ul>

      <nav v-if="totalPages > 1" class="task-pagination" aria-label="任务分页">
        <button type="button" :disabled="pageNumber <= 1" @click="pageNumber -= 1">上一页</button>
        <span>{{ pageNumber }} / {{ totalPages }}</span>
        <button type="button" :disabled="pageNumber >= totalPages" @click="pageNumber += 1">
          下一页
        </button>
      </nav>
    </template>
  </section>
</template>
