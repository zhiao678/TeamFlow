import { onScopeDispose, ref, watch, type Ref } from 'vue'
import { fetchConversationAttachmentContent } from '@/api/conversations'
import { sessionToken } from '@/api/session'
import { teamErrorStatus } from '@/api/team-result'
import { formatAttachmentLoadError, isRequestCanceled } from '@/utils/chat-attachments'

export type AttachmentLoadStatus = 'idle' | 'queued' | 'loading' | 'loaded' | 'error'

export interface AttachmentLoadEntry {
  status: AttachmentLoadStatus
  objectUrl: string | null
  error: string
  errorStatus: number | null
}

export interface UseConversationAttachmentLoaderOptions {
  maxConcurrency?: number
  onForbidden?: (cause: unknown) => void
}

const IDLE_ENTRY: AttachmentLoadEntry = Object.freeze({
  status: 'idle',
  objectUrl: null,
  error: '',
  errorStatus: null,
})

function safeRevokeUrl(url: string | null) {
  if (!url) return
  URL.revokeObjectURL(url)
}

export function useConversationAttachmentLoader(
  conversationId: Ref<number>,
  options: UseConversationAttachmentLoaderOptions = {},
) {
  const maxConcurrency = Math.max(1, options.maxConcurrency ?? 4)
  const entries = ref<Record<number, AttachmentLoadEntry>>({})

  let epoch = 0
  let disposed = false
  const queue: number[] = []
  const inFlight = new Map<number, AbortController>()

  function resetAll() {
    epoch++
    queue.length = 0
    for (const controller of inFlight.values()) {
      controller.abort()
    }
    inFlight.clear()
    for (const entry of Object.values(entries.value)) {
      safeRevokeUrl(entry.objectUrl)
    }
    entries.value = {}
  }

  function getEntry(attachmentId: number): AttachmentLoadEntry {
    return entries.value[attachmentId] ?? IDLE_ENTRY
  }

  function pumpQueue() {
    if (disposed || !sessionToken.value) return
    while (inFlight.size < maxConcurrency && queue.length > 0) {
      const attachmentId = queue.shift()
      if (attachmentId === undefined) continue
      const current = entries.value[attachmentId]
      if (!current || current.status !== 'queued' || inFlight.has(attachmentId)) continue
      void startLoad(attachmentId)
    }
  }

  async function startLoad(attachmentId: number) {
    if (disposed || !sessionToken.value || inFlight.has(attachmentId)) return
    const run = epoch
    const targetToken = sessionToken.value
    const controller = new AbortController()
    inFlight.set(attachmentId, controller)
    entries.value[attachmentId] = {
      status: 'loading',
      objectUrl: null,
      error: '',
      errorStatus: null,
    }

    try {
      const blob = await fetchConversationAttachmentContent(attachmentId, controller.signal)
      if (run !== epoch || sessionToken.value !== targetToken || controller.signal.aborted) return

      const previousUrl = entries.value[attachmentId]?.objectUrl ?? null
      const objectUrl = URL.createObjectURL(blob)
      safeRevokeUrl(previousUrl)
      entries.value[attachmentId] = {
        status: 'loaded',
        objectUrl,
        error: '',
        errorStatus: null,
      }
    } catch (cause) {
      if (
        run !== epoch ||
        sessionToken.value !== targetToken ||
        controller.signal.aborted ||
        isRequestCanceled(cause)
      ) {
        return
      }
      const status = teamErrorStatus(cause) ?? null
      if (status === 403) {
        resetAll()
        options.onForbidden?.(cause)
        return
      }
      entries.value[attachmentId] = {
        status: 'error',
        objectUrl: null,
        error: formatAttachmentLoadError(cause),
        errorStatus: status,
      }
    } finally {
      if (inFlight.get(attachmentId) === controller) {
        inFlight.delete(attachmentId)
      }
      if (run === epoch && !disposed) {
        pumpQueue()
      }
    }
  }

  function requestLoad(attachmentId: number) {
    if (
      disposed ||
      !sessionToken.value ||
      !Number.isSafeInteger(attachmentId) ||
      attachmentId <= 0
    ) {
      return
    }
    const existing = entries.value[attachmentId]
    if (existing && existing.status !== 'idle') return
    entries.value[attachmentId] = {
      status: 'queued',
      objectUrl: null,
      error: '',
      errorStatus: null,
    }
    queue.push(attachmentId)
    pumpQueue()
  }

  function retryLoad(attachmentId: number): boolean {
    if (
      disposed ||
      !sessionToken.value ||
      !Number.isSafeInteger(attachmentId) ||
      attachmentId <= 0
    ) {
      return false
    }
    if (inFlight.has(attachmentId)) return false
    const existing = entries.value[attachmentId]
    if (
      existing &&
      (existing.status === 'queued' ||
        existing.status === 'loading' ||
        existing.status === 'loaded')
    ) {
      return false
    }
    if (existing?.objectUrl) {
      safeRevokeUrl(existing.objectUrl)
    }
    entries.value[attachmentId] = {
      status: 'queued',
      objectUrl: null,
      error: '',
      errorStatus: null,
    }
    queue.push(attachmentId)
    pumpQueue()
    return true
  }

  function markDecodeError(attachmentId: number) {
    const existing = entries.value[attachmentId]
    if (existing?.objectUrl) {
      safeRevokeUrl(existing.objectUrl)
    }
    entries.value[attachmentId] = {
      status: 'error',
      objectUrl: null,
      error: '图片无法显示，请重试',
      errorStatus: null,
    }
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
    entries,
    getEntry,
    requestLoad,
    retryLoad,
    markDecodeError,
    reset: resetAll,
  }
}
