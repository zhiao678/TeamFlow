import { request } from './request'
import { unwrapTeamResult, type TeamResult } from './team-result'
import type {
  Conversation,
  ConversationMessage,
  ConversationRead,
  MessagePage,
  MessageQuery,
  SendMessageInput,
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
