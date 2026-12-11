export type ConversationType = 'DIRECT' | 'TEAM'
export type ConversationStatus = 'ACTIVE' | 'READ_ONLY'
export type MessageType = 'TEXT' | 'IMAGE' | 'MIXED'
export type ConversationAttachmentStatus = 'UPLOADED' | 'ATTACHED' | 'EXPIRED'
export interface UploadedAttachment {
  id: number
  conversationId: number
  uploaderId: number
  originalName: string
  contentType: string
  sizeBytes: number
  width: number
  height: number
  status: ConversationAttachmentStatus
  createdAt: string
}
export interface MessageAttachment {
  id: number
  originalName: string
  contentType: string
  sizeBytes: number
  width: number
  height: number
  contentUrl: string
  sortOrder?: number
}
export interface Conversation {
  id: number
  type: ConversationType
  recruitmentId: number | null
  status: ConversationStatus
  createdAt: string
  otherUserId: number | null
  otherUserDisplayName: string | null
  lastMessage: string | null
  lastMessageAt: string | null
  unreadCount: number
}
export interface ConversationMessage {
  id: number
  conversationId: number
  senderId: number
  senderDisplayName: string
  clientMessageId: string
  sourceRecruitmentId: number | null
  content: string
  status: string
  createdAt: string
  messageType: MessageType
  attachments: MessageAttachment[]
}
export interface MessageQuery {
  page?: number
  pageSize?: number
  afterMessageId?: number
}
export interface MessagePage {
  records: ConversationMessage[]
  page: number
  pageSize: number
  total: number
  hasMore: boolean
  unreadCount: number
}
export interface SendMessageInput {
  readonly clientMessageId: string
  readonly content: string
  readonly sourceRecruitmentId?: number
  readonly attachmentIds?: readonly number[]
}
export interface ConversationRead {
  conversationId: number
  lastReadMessageId: number | null
  unreadCount: number
}
