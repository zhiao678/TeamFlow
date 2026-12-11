import { computed, onScopeDispose, ref, watch, type Ref } from 'vue'
import { uploadConversationAttachment } from '@/api/conversations'
import { sessionToken } from '@/api/session'
import { teamErrorStatus } from '@/api/team-result'
import {
  MAX_IMAGE_ATTACHMENTS,
  createAttachmentUuid,
  formatAttachmentUploadError,
  formatRejectedImagesSummary,
  isReadOnlyUploadConflict,
  isRequestCanceled,
  isUploadConflictRequiringNewUuid,
  validateReplacementImage,
  validateSelectedImages,
  type RejectedImageFile,
} from '@/utils/chat-attachments'
import type { UploadedAttachment } from '@/types/conversation'

export type ImageDraftStatus = 'queued' | 'uploading' | 'uploaded' | 'failed'

export interface ImageDraftItem {
  localId: string
  file: File
  fileName: string
  sizeBytes: number
  previewUrl: string
  clientUploadId: string
  status: ImageDraftStatus
  error: string
  errorStatus: number | null
  needsNewUploadId: boolean
  attachment: UploadedAttachment | null
  attachmentId: number | null
  generation: number
}

export interface UseImageAttachmentsDraftOptions {
  locked?: Ref<boolean>
  maxConcurrency?: number
  onUploadForbidden?: (cause: unknown) => void
  onUploadNotFound?: (cause: unknown) => void
  onConversationReadOnly?: (cause: unknown) => void
}

function safeRevokeUrl(url: string) {
  if (!url) return
  URL.revokeObjectURL(url)
}

export function useImageAttachmentsDraft(
  conversationId: Ref<number>,
  options: UseImageAttachmentsDraftOptions = {},
) {
  const locked = options.locked ?? ref(false)
  const maxConcurrency = Math.max(1, options.maxConcurrency ?? 2)

  const items = ref<ImageDraftItem[]>([])
  const validationNotice = ref('')

  let epoch = 0
  let disposed = false
  const queue: string[] = []
  const inFlight = new Map<string, AbortController>()

  const totalBytes = computed(() => items.value.reduce((sum, item) => sum + item.sizeBytes, 0))
  const remainingSlots = computed(() => Math.max(0, MAX_IMAGE_ATTACHMENTS - items.value.length))
  const hasItems = computed(() => items.value.length > 0)
  const uploadingCount = computed(
    () =>
      items.value.filter((item) => item.status === 'queued' || item.status === 'uploading').length,
  )
  const failedCount = computed(() => items.value.filter((item) => item.status === 'failed').length)
  const uploadedAttachmentIds = computed(() =>
    items.value
      .filter((item) => item.status === 'uploaded' && item.attachmentId !== null)
      .map((item) => item.attachmentId as number),
  )
  const hasUploading = computed(() => uploadingCount.value > 0)
  const hasFailed = computed(() => failedCount.value > 0)
  const hasBlockingItems = computed(() =>
    items.value.some((item) => item.status !== 'uploaded' || item.attachmentId === null),
  )

  function removeFromQueue(localId: string) {
    let idx = queue.indexOf(localId)
    while (idx !== -1) {
      queue.splice(idx, 1)
      idx = queue.indexOf(localId)
    }
  }

  function resetAll() {
    epoch++
    queue.length = 0
    for (const controller of inFlight.values()) {
      controller.abort()
    }
    inFlight.clear()
    for (const item of items.value) {
      safeRevokeUrl(item.previewUrl)
    }
    items.value = []
    validationNotice.value = ''
  }

  function pumpQueue() {
    if (disposed || !sessionToken.value) return
    while (inFlight.size < maxConcurrency && queue.length > 0) {
      const localId = queue.shift()
      if (!localId) continue
      const item = items.value.find((row) => row.localId === localId)
      if (!item || item.status !== 'queued' || inFlight.has(localId)) continue
      void startUpload(item)
    }
  }

  async function startUpload(item: ImageDraftItem) {
    if (disposed || !sessionToken.value || inFlight.has(item.localId)) return
    const run = epoch
    const targetConversationId = conversationId.value
    const targetToken = sessionToken.value
    const localId = item.localId
    const uploadGeneration = item.generation
    const uploadId = item.clientUploadId
    const file = item.file

    const controller = new AbortController()
    inFlight.set(localId, controller)
    item.status = 'uploading'
    item.error = ''
    item.errorStatus = null

    try {
      const uploaded = await uploadConversationAttachment(
        targetConversationId,
        file,
        uploadId,
        controller.signal,
      )
      if (run !== epoch || sessionToken.value !== targetToken || controller.signal.aborted) return
      const current = items.value.find((row) => row.localId === localId)
      if (!current || current.generation !== uploadGeneration) return

      if (uploaded.status === 'EXPIRED') {
        current.status = 'failed'
        current.attachment = null
        current.attachmentId = null
        current.errorStatus = 409
        current.needsNewUploadId = true
        current.error = '原上传记录已过期，请点击重新上传'
        return
      }

      current.status = 'uploaded'
      current.attachment = uploaded
      current.attachmentId = uploaded.id
      current.error = ''
      current.errorStatus = null
      current.needsNewUploadId = false
    } catch (cause) {
      if (
        run !== epoch ||
        sessionToken.value !== targetToken ||
        controller.signal.aborted ||
        isRequestCanceled(cause)
      ) {
        return
      }
      const current = items.value.find((row) => row.localId === localId)
      if (!current || current.generation !== uploadGeneration) return

      const status = teamErrorStatus(cause) ?? null
      current.status = 'failed'
      current.attachment = null
      current.attachmentId = null
      current.errorStatus = status
      current.needsNewUploadId = isUploadConflictRequiringNewUuid(cause)
      current.error = formatAttachmentUploadError(cause)

      if (status === 403) {
        options.onUploadForbidden?.(cause)
      } else if (status === 404) {
        options.onUploadNotFound?.(cause)
      } else if (isReadOnlyUploadConflict(cause)) {
        options.onConversationReadOnly?.(cause)
      }
    } finally {
      if (inFlight.get(localId) === controller) {
        inFlight.delete(localId)
      }
      if (run === epoch && !disposed) {
        pumpQueue()
      }
    }
  }

  function addFiles(inputFiles: FileList | readonly File[]): {
    addedCount: number
    rejected: RejectedImageFile[]
  } {
    if (
      disposed ||
      locked.value ||
      !sessionToken.value ||
      !Number.isSafeInteger(conversationId.value) ||
      conversationId.value <= 0
    ) {
      return { addedCount: 0, rejected: [] }
    }
    const files = Array.from(inputFiles)
    if (!files.length) return { addedCount: 0, rejected: [] }

    const { accepted, rejected } = validateSelectedImages(
      files,
      items.value.length,
      totalBytes.value,
    )
    validationNotice.value = formatRejectedImagesSummary(rejected)

    for (const file of accepted) {
      const localId = createAttachmentUuid()
      const item: ImageDraftItem = {
        localId,
        file,
        fileName: file.name || '未命名图片',
        sizeBytes: file.size,
        previewUrl: URL.createObjectURL(file),
        clientUploadId: createAttachmentUuid(),
        status: 'queued',
        error: '',
        errorStatus: null,
        needsNewUploadId: false,
        attachment: null,
        attachmentId: null,
        generation: 1,
      }
      items.value.push(item)
      queue.push(localId)
    }

    pumpQueue()
    return { addedCount: accepted.length, rejected }
  }

  function retryItem(localId: string, retryOptions: { forceNewUploadId?: boolean } = {}): boolean {
    if (disposed || locked.value || !sessionToken.value) return false
    const item = items.value.find((row) => row.localId === localId)
    if (!item || inFlight.has(localId)) return false
    if (item.status === 'queued' || item.status === 'uploading') return false
    if (item.status === 'uploaded' && !retryOptions.forceNewUploadId) return false

    if (retryOptions.forceNewUploadId || item.needsNewUploadId) {
      item.clientUploadId = createAttachmentUuid()
      item.needsNewUploadId = false
      item.generation++
    }
    item.status = 'queued'
    item.error = ''
    item.errorStatus = null
    item.attachment = null
    item.attachmentId = null
    removeFromQueue(localId)
    queue.push(localId)
    pumpQueue()
    return true
  }

  function replaceFile(localId: string, file: File): { ok: boolean; error: string } {
    if (disposed || locked.value || !sessionToken.value) {
      return { ok: false, error: '当前状态不可替换图片' }
    }
    const item = items.value.find((row) => row.localId === localId)
    if (!item) return { ok: false, error: '图片草稿不存在' }
    if (item.status === 'uploading' || inFlight.has(localId)) {
      return { ok: false, error: '图片正在上传，请稍后再试' }
    }

    const otherBytes = totalBytes.value - item.sizeBytes
    const validationError = validateReplacementImage(file, otherBytes)
    if (validationError) {
      validationNotice.value = `「${file.name || '未命名图片'}」替换失败：${validationError}`
      return { ok: false, error: validationError }
    }

    removeFromQueue(localId)
    const oldPreviewUrl = item.previewUrl
    item.file = file
    item.fileName = file.name || '未命名图片'
    item.sizeBytes = file.size
    item.previewUrl = URL.createObjectURL(file)
    safeRevokeUrl(oldPreviewUrl)

    item.clientUploadId = createAttachmentUuid()
    item.status = 'queued'
    item.error = ''
    item.errorStatus = null
    item.needsNewUploadId = false
    item.attachment = null
    item.attachmentId = null
    item.generation++
    validationNotice.value = ''

    queue.push(localId)
    pumpQueue()
    return { ok: true, error: '' }
  }

  function removeItem(localId: string): boolean {
    if (disposed || locked.value) return false
    const index = items.value.findIndex((row) => row.localId === localId)
    if (index === -1) return false

    removeFromQueue(localId)
    const controller = inFlight.get(localId)
    if (controller) {
      inFlight.delete(localId)
      controller.abort()
    }
    const [removed] = items.value.splice(index, 1)
    if (removed) {
      safeRevokeUrl(removed.previewUrl)
    }
    pumpQueue()
    return true
  }

  function clear(force = false): boolean {
    if (!force && locked.value) return false
    resetAll()
    return true
  }

  function dismissValidationNotice() {
    validationNotice.value = ''
  }

  watch(
    [conversationId, sessionToken],
    () => {
      resetAll()
    },
    { flush: 'sync' },
  )

  onScopeDispose(() => {
    disposed = true
    resetAll()
  })

  return {
    items,
    validationNotice,
    totalBytes,
    remainingSlots,
    hasItems,
    uploadingCount,
    failedCount,
    uploadedAttachmentIds,
    hasUploading,
    hasFailed,
    hasBlockingItems,
    addFiles,
    retryItem,
    replaceFile,
    removeItem,
    clear,
    dismissValidationNotice,
  }
}
