import type { ConversationMessage, MessageAttachment } from '@/types/conversation'

export const BOTTOM_THRESHOLD = 48

export interface AttachmentBoxSize {
  width: number
  height: number
  aspectRatio: string
}

export function isNearBottom(
  scrollHeight: number,
  scrollTop: number,
  clientHeight: number,
  threshold = BOTTOM_THRESHOLD,
): boolean {
  if (scrollHeight <= clientHeight) return true
  return scrollHeight - scrollTop - clientHeight <= threshold
}

export function getAvatarInitial(displayName?: string | null): string {
  const trimmed = displayName?.trim()
  if (!trimmed) return '用'
  return Array.from(trimmed)[0]?.toUpperCase() || '用'
}

export function formatFullTimestamp(iso: string): string {
  if (!iso) return ''
  return iso.replace('T', ' ').slice(0, 19)
}

export function formatMessageClock(iso: string): string {
  const full = formatFullTimestamp(iso)
  if (full.length >= 19) return full.slice(11, 19)
  return full
}

export function getMessageDateKey(iso: string): string {
  const full = formatFullTimestamp(iso)
  return full.length >= 10 ? full.slice(0, 10) : ''
}

export function shouldShowMessageText(
  message: Pick<ConversationMessage, 'messageType' | 'content' | 'attachments'>,
): boolean {
  if (message.messageType === 'IMAGE') {
    return false
  }
  if (message.messageType === 'MIXED') {
    return message.content.trim().length > 0
  }
  return true
}

export function sortMessageAttachments(
  attachments: readonly MessageAttachment[],
): MessageAttachment[] {
  const hasSortOrder = attachments.some(
    (item) => typeof item.sortOrder === 'number' && Number.isFinite(item.sortOrder),
  )
  if (!hasSortOrder) return [...attachments]
  return attachments
    .map((item, index) => ({ item, index }))
    .sort((a, b) => {
      const orderA =
        typeof a.item.sortOrder === 'number' && Number.isFinite(a.item.sortOrder)
          ? a.item.sortOrder
          : Number.MAX_SAFE_INTEGER
      const orderB =
        typeof b.item.sortOrder === 'number' && Number.isFinite(b.item.sortOrder)
          ? b.item.sortOrder
          : Number.MAX_SAFE_INTEGER
      return orderA - orderB || a.index - b.index
    })
    .map((entry) => entry.item)
}

/**
 * 依据附件原始宽高预留稳定展示盒尺寸，降低图片异步加载时的历史视口跳动。
 */
export function computeAttachmentBoxSize(
  rawWidth?: number,
  rawHeight?: number,
  single = true,
): AttachmentBoxSize {
  if (!single) {
    return { width: 112, height: 112, aspectRatio: '1 / 1' }
  }
  const maxWidth = 260
  const maxHeight = 240
  const minWidth = 120
  const minHeight = 84
  if (
    typeof rawWidth !== 'number' ||
    typeof rawHeight !== 'number' ||
    !Number.isFinite(rawWidth) ||
    !Number.isFinite(rawHeight) ||
    rawWidth <= 0 ||
    rawHeight <= 0
  ) {
    return { width: 200, height: 140, aspectRatio: '10 / 7' }
  }
  const rawRatio = rawWidth / rawHeight
  const clampedRatio = Math.min(2.2, Math.max(0.45, rawRatio))
  let width = Math.min(maxWidth, Math.max(minWidth, rawWidth))
  let height = Math.round(width / clampedRatio)
  if (height > maxHeight) {
    height = maxHeight
    width = Math.round(height * clampedRatio)
  }
  if (height < minHeight) {
    height = minHeight
    width = Math.min(maxWidth, Math.round(height * clampedRatio))
  }
  width = Math.max(minWidth, Math.min(maxWidth, width))
  return {
    width,
    height,
    aspectRatio: `${width} / ${height}`,
  }
}

export function formatFileSize(bytes?: number): string {
  if (typeof bytes !== 'number' || !Number.isFinite(bytes) || bytes <= 0) return ''
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

export function countMessagesAfter(
  messages: readonly ConversationMessage[],
  afterId: number,
): number {
  if (afterId <= 0) return 0
  let count = 0
  for (let i = messages.length - 1; i >= 0; i--) {
    const row = messages[i]
    if (!row || row.id <= afterId) break
    count++
  }
  return count
}
