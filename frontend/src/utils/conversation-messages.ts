import type { ConversationMessage, SendMessageInput } from '@/types/conversation'

/** attachmentIds 只接收已上传的附件，顺序由发件人选择。 */
export function createMessageDraft(
  content: string,
  sourceRecruitmentId?: number,
  attachmentIds: readonly number[] = [],
): SendMessageInput {
  if (content.length > 2000 || (!content.trim() && !attachmentIds.length))
    throw new Error('请输入消息或选择图片，文字最多 2000 字符')
  if (
    attachmentIds.length > 9 ||
    attachmentIds.some((id) => !Number.isSafeInteger(id) || id <= 0) ||
    new Set(attachmentIds).size !== attachmentIds.length
  )
    throw new Error('每条消息最多可关联 9 个不同的有效图片附件')
  if (
    sourceRecruitmentId !== undefined &&
    (!Number.isSafeInteger(sourceRecruitmentId) || sourceRecruitmentId <= 0)
  )
    throw new Error('来源招募编号必须为正整数')
  return {
    clientMessageId: crypto.randomUUID(),
    content,
    ...(sourceRecruitmentId === undefined ? {} : { sourceRecruitmentId }),
    ...(attachmentIds.length ? { attachmentIds: [...attachmentIds] } : {}),
  }
}
/** 历史、轮询和发送结果共用；只合并同一会话，按服务端 ID 去重、升序排列。 */
export function mergeConversationMessages(
  conversationId: number,
  current: readonly ConversationMessage[],
  incoming: readonly ConversationMessage[],
): ConversationMessage[] {
  const rows = [...current, ...incoming]
  if (rows.some((row) => row.conversationId !== conversationId))
    throw new Error('不能合并不同会话的消息')
  return [...new Map(rows.map((row) => [row.id, row])).values()].sort((a, b) => a.id - b.id)
}
