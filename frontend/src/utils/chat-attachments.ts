import axios from 'axios'
import { teamErrorMessage, teamErrorStatus } from '@/api/team-result'

export const ALLOWED_IMAGE_MIME_TYPES = ['image/jpeg', 'image/png', 'image/webp'] as const
export const ALLOWED_IMAGE_EXTENSIONS = ['.jpg', '.jpeg', '.png', '.webp'] as const
export const IMAGE_FILE_ACCEPT = ALLOWED_IMAGE_MIME_TYPES.join(',')

export const MAX_IMAGE_FILE_BYTES = 10 * 1024 * 1024
export const MAX_IMAGE_ATTACHMENTS = 9
export const MAX_TOTAL_IMAGE_BYTES = 30 * 1024 * 1024

const ALLOWED_MIME_SET = new Set<string>(ALLOWED_IMAGE_MIME_TYPES)
const UUID_PATTERN = /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/

export interface RejectedImageFile {
  fileName: string
  reason: string
}

export interface SelectedImagesValidation {
  accepted: File[]
  rejected: RejectedImageFile[]
}

export function createAttachmentUuid(): string {
  if (typeof globalThis.crypto?.randomUUID === 'function') {
    return globalThis.crypto.randomUUID()
  }
  const bytes = new Uint8Array(16)
  if (typeof globalThis.crypto?.getRandomValues === 'function') {
    globalThis.crypto.getRandomValues(bytes)
  } else {
    for (let i = 0; i < bytes.length; i++) {
      bytes[i] = Math.floor(Math.random() * 256)
    }
  }
  bytes[6] = ((bytes[6] ?? 0) & 0x0f) | 0x40
  bytes[8] = ((bytes[8] ?? 0) & 0x3f) | 0x80
  const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('')
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`
}

export function isValidAttachmentUuid(value: string): boolean {
  return UUID_PATTERN.test(value)
}

export function isSupportedImageFile(file: Pick<File, 'type' | 'name'>): boolean {
  const mime = file.type.trim().toLowerCase()
  if (mime) {
    return ALLOWED_MIME_SET.has(mime)
  }
  const lowerName = file.name.trim().toLowerCase()
  return ALLOWED_IMAGE_EXTENSIONS.some((ext) => lowerName.endsWith(ext))
}

function validateSingleImageBasics(file: Pick<File, 'name' | 'size' | 'type'>): string | null {
  if (!isSupportedImageFile(file)) {
    return '仅支持 JPEG、PNG、WebP 格式图片'
  }
  if (!Number.isFinite(file.size) || file.size <= 0) {
    return '图片文件为空，请选择有效图片'
  }
  if (file.size > MAX_IMAGE_FILE_BYTES) {
    return '单张图片不能超过 10 MiB'
  }
  return null
}

export function validateSelectedImages(
  files: readonly File[],
  currentCount: number,
  currentTotalBytes: number,
): SelectedImagesValidation {
  const accepted: File[] = []
  const rejected: RejectedImageFile[] = []
  let count = Math.max(0, currentCount)
  let totalBytes = Math.max(0, currentTotalBytes)

  for (const file of files) {
    const fileName = file.name || '未命名图片'
    const basicError = validateSingleImageBasics(file)
    if (basicError) {
      rejected.push({ fileName, reason: basicError })
      continue
    }
    if (count >= MAX_IMAGE_ATTACHMENTS) {
      rejected.push({ fileName, reason: `每条消息最多选择 ${MAX_IMAGE_ATTACHMENTS} 张图片` })
      continue
    }
    if (totalBytes + file.size > MAX_TOTAL_IMAGE_BYTES) {
      rejected.push({ fileName, reason: '每条消息图片合计不能超过 30 MiB' })
      continue
    }
    accepted.push(file)
    count++
    totalBytes += file.size
  }

  return { accepted, rejected }
}

export function validateReplacementImage(file: File, otherItemsTotalBytes: number): string | null {
  const basicError = validateSingleImageBasics(file)
  if (basicError) return basicError
  if (Math.max(0, otherItemsTotalBytes) + file.size > MAX_TOTAL_IMAGE_BYTES) {
    return '每条消息图片合计不能超过 30 MiB'
  }
  return null
}

export function formatRejectedImagesSummary(rejected: readonly RejectedImageFile[]): string {
  if (!rejected.length) return ''
  if (rejected.length === 1) {
    const item = rejected[0]
    return item ? `「${item.fileName}」未添加：${item.reason}` : ''
  }
  const preview = rejected
    .slice(0, 3)
    .map((item) => `「${item.fileName}」（${item.reason}）`)
    .join('、')
  const rest = rejected.length > 3 ? ` 等 ${rejected.length} 张` : ''
  return `以下图片未添加：${preview}${rest}`
}

export function sameAttachmentIds(a?: readonly number[], b?: readonly number[]): boolean {
  const left = a ?? []
  const right = b ?? []
  if (left.length !== right.length) return false
  return left.every((id, index) => id === right[index])
}

export function isRequestCanceled(cause: unknown): boolean {
  if (axios.isCancel(cause)) return true
  if (axios.isAxiosError(cause) && cause.code === 'ERR_CANCELED') return true
  if (cause instanceof Error && (cause.name === 'AbortError' || cause.name === 'CanceledError')) {
    return true
  }
  return false
}

export function extractAttachmentServerMessage(cause: unknown): string {
  if (axios.isAxiosError(cause)) {
    const data = cause.response?.data as { message?: unknown } | undefined
    if (data && typeof data.message === 'string') {
      return data.message.trim()
    }
  }
  if (cause instanceof Error && typeof cause.message === 'string') {
    return cause.message.trim()
  }
  return ''
}

export function isReadOnlyUploadConflict(cause: unknown): boolean {
  if (teamErrorStatus(cause) !== 409) return false
  return extractAttachmentServerMessage(cause).toLowerCase().includes('read-only')
}

export function isUploadConflictRequiringNewUuid(cause: unknown): boolean {
  if (teamErrorStatus(cause) !== 409) return false
  return !isReadOnlyUploadConflict(cause)
}

export function formatAttachmentUploadError(cause: unknown): string {
  const status = teamErrorStatus(cause)
  const raw = extractAttachmentServerMessage(cause).toLowerCase()

  if (status === 400) {
    if (raw.includes('20 megapixels') || raw.includes('dimensions')) {
      return '图片尺寸无效或像素超过 2000 万限制'
    }
    if (raw.includes('10 mib') || raw.includes('size limit') || raw.includes('exceeds')) {
      return '单张图片不能超过 10 MiB'
    }
    if (
      raw.includes('unsupported') ||
      raw.includes('invalid') ||
      raw.includes('webp') ||
      raw.includes('png') ||
      raw.includes('jpeg')
    ) {
      return '图片格式不受支持或文件已损坏（仅支持 JPEG、PNG、WebP）'
    }
    return '图片不符合上传要求，请检查格式与大小'
  }

  if (status === 401) {
    return '登录已失效，请重新登录'
  }

  if (status === 403) {
    if (raw.includes('blocked')) {
      return '私聊发送受限，当前无法上传图片'
    }
    return '无权在此会话上传图片，成员或会话状态可能已变化'
  }

  if (status === 404) {
    return '会话不存在或已失效'
  }

  if (status === 409) {
    if (raw.includes('read-only')) {
      return '此会话已只读，不能上传图片'
    }
    return '原上传记录已过期或冲突，请点击重新上传'
  }

  if (status === 500) {
    return '图片保存失败，请重试'
  }

  return teamErrorMessage(cause)
}

export function formatAttachmentLoadError(cause: unknown): string {
  const status = teamErrorStatus(cause)
  if (status === 401) return '登录已失效，请重新登录'
  if (status === 403) return '当前账号已无权查看该会话图片'
  if (status === 404) return '图片不存在或已失效'
  if (status === 500) return '图片读取失败，请重试'
  return '图片加载失败，请重试'
}
