import { request } from './request'
import { unwrapTeamResult, type TeamResult } from './team-result'
import type {
  Conversation,
  ConversationMessage,
  ConversationRead,
  MessagePage,
  MessageQuery,
  SendMessageInput,
  UploadedAttachment,
} from '@/types/conversation'

type MessageResponse = Omit<ConversationMessage, 'messageType' | 'attachments'> &
  Partial<Pick<ConversationMessage, 'messageType' | 'attachments'>>

function normalizeMessage(message: MessageResponse): ConversationMessage {
  return {
    ...message,
    messageType: message.messageType ?? 'TEXT',
    attachments: message.attachments ?? [],
  }
}

export const listConversations = (signal?: AbortSignal) =>
  unwrapTeamResult(request.get<TeamResult<Conversation[]>>('/conversations', { signal }))
export const createPrivateConversation = (targetUserId: number) =>
  unwrapTeamResult(
    request.post<TeamResult<Conversation>>('/conversations/private', { targetUserId }),
  )
export const getTeamConversation = (recruitmentId: number, signal?: AbortSignal) =>
  unwrapTeamResult(
    request.get<TeamResult<Conversation>>(`/recruitments/${recruitmentId}/team-conversation`, {
      signal,
    }),
  )
export async function listMessages(
  conversationId: number,
  params: MessageQuery = {},
  signal?: AbortSignal,
) {
  const page = await unwrapTeamResult(
    request.get<TeamResult<Omit<MessagePage, 'records'> & { records: MessageResponse[] }>>(
      `/conversations/${conversationId}/messages`,
      {
        params,
        signal,
      },
    ),
  )
  return { ...page, records: page.records.map(normalizeMessage) }
}
// clientMessageId 由调用方创建并保存，失败重试原样复用；这里不生成新 ID。
export async function sendMessage(
  conversationId: number,
  input: SendMessageInput,
  signal?: AbortSignal,
) {
  const message = await unwrapTeamResult(
    request.post<TeamResult<MessageResponse>>(`/conversations/${conversationId}/messages`, input, {
      signal,
    }),
  )
  return normalizeMessage(message)
}
export const markConversationRead = (conversationId: number, lastReadMessageId: number) =>
  unwrapTeamResult(
    request.patch<TeamResult<ConversationRead>>(`/conversations/${conversationId}/read`, {
      lastReadMessageId,
    }),
  )

// clientUploadId 由调用方创建并保存，同文件失败重试原样复用；替换或过期重传时生成新 UUID。
export function uploadConversationAttachment(
  conversationId: number,
  file: File,
  clientUploadId: string,
  signal?: AbortSignal,
) {
  if (!Number.isSafeInteger(conversationId) || conversationId <= 0) {
    return Promise.reject(new Error('会话编号无效'))
  }
  const formData = new FormData()
  formData.append('file', file)
  formData.append('clientUploadId', clientUploadId)
  return unwrapTeamResult(
    request.post<TeamResult<UploadedAttachment>>(
      `/conversations/${conversationId}/attachments`,
      formData,
      {
        signal,
        timeout: 60000,
      },
    ),
  )
}

export async function fetchConversationAttachmentContent(
  attachmentId: number,
  signal?: AbortSignal,
): Promise<Blob> {
  if (!Number.isSafeInteger(attachmentId) || attachmentId <= 0) {
    throw new Error('附件编号无效')
  }
  const response = await request.get<Blob>(`/conversation-attachments/${attachmentId}/content`, {
    responseType: 'blob',
    signal,
    timeout: 30000,
  })
  return response.data
}
