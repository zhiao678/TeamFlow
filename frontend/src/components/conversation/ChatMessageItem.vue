<script setup lang="ts">
import { computed } from 'vue'
import ChatAttachmentPlaceholder from './ChatAttachmentPlaceholder.vue'
import {
  formatFullTimestamp,
  formatMessageClock,
  getAvatarInitial,
  shouldShowMessageText,
  sortMessageAttachments,
} from '@/utils/chat-scroll'
import type { ConversationMessage } from '@/types/conversation'

const props = defineProps<{
  message: ConversationMessage
  isMine: boolean
  showDateDivider?: boolean
  dateLabel?: string
}>()

const senderName = computed(() => props.message.senderDisplayName?.trim() || '成员')
const avatarChar = computed(() => getAvatarInitial(senderName.value))
const clockLabel = computed(() => formatMessageClock(props.message.createdAt))
const fullTimestamp = computed(() => formatFullTimestamp(props.message.createdAt))
const showText = computed(() => shouldShowMessageText(props.message))
const orderedAttachments = computed(() => sortMessageAttachments(props.message.attachments))
const hasAttachments = computed(() => orderedAttachments.value.length > 0)
const showImageFallback = computed(
  () => props.message.messageType === 'IMAGE' && !hasAttachments.value,
)
</script>

<template>
  <div class="chat-message-wrap">
    <div v-if="showDateDivider && dateLabel" class="chat-date-divider" role="separator">
      <span>{{ dateLabel }}</span>
    </div>
    <!-- 同日历史插入后日期条会消失，滚动锚点应跟随消息行。 -->
    <article class="chat-message-row" :class="{ 'is-mine': isMine }" :data-message-id="message.id">
      <span class="chat-avatar" :class="{ 'is-mine': isMine }" aria-hidden="true">{{
        avatarChar
      }}</span>
      <div class="chat-message-body">
        <header class="chat-message-meta">
          <span class="chat-sender-name">{{ senderName }}</span>
          <time class="chat-message-time" :datetime="message.createdAt" :title="fullTimestamp">{{
            clockLabel
          }}</time>
        </header>
        <div class="chat-message-stack">
          <p v-if="showText" class="chat-bubble" :class="{ 'is-mine': isMine }">
            {{ message.content }}
          </p>
          <div v-if="hasAttachments" class="chat-attachments-slot">
            <slot
              name="attachments"
              :attachments="orderedAttachments"
              :message="message"
              :is-mine="isMine"
            >
              <ChatAttachmentPlaceholder
                :attachments="orderedAttachments"
                :message-id="message.id"
              />
            </slot>
          </div>
          <p
            v-else-if="showImageFallback"
            class="chat-bubble is-placeholder"
            :class="{ 'is-mine': isMine }"
          >
            [图片]
          </p>
        </div>
        <RouterLink
          v-if="message.sourceRecruitmentId"
          :to="`/recruitments/${message.sourceRecruitmentId}`"
          class="chat-source-link"
          >来源招募 #{{ message.sourceRecruitmentId }}</RouterLink
        >
      </div>
    </article>
  </div>
</template>

<style scoped>
.chat-message-wrap {
  margin-bottom: 16px;
}
.chat-message-wrap:last-child {
  margin-bottom: 4px;
}
.chat-date-divider {
  display: flex;
  align-items: center;
  justify-content: center;
  margin: 14px 0 18px;
}
.chat-date-divider span {
  font-size: 11px;
  color: #78849a;
  background: #f0f3f8;
  padding: 2px 10px;
  border-radius: 999px;
}
.chat-message-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  min-width: 0;
}
.chat-message-row.is-mine {
  flex-direction: row-reverse;
}
.chat-avatar {
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border-radius: 50%;
  flex-shrink: 0;
  font-size: 14px;
  font-weight: 600;
  background: #edf1f8;
  color: #33425c;
  user-select: none;
}
.chat-avatar.is-mine {
  background: #e4edff;
  color: #2b5be0;
}
.chat-message-body {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  min-width: 0;
  max-width: min(74%, 580px);
}
.chat-message-row.is-mine .chat-message-body {
  align-items: flex-end;
}
.chat-message-meta {
  display: flex;
  align-items: baseline;
  gap: 8px;
  max-width: 100%;
  font-size: 12px;
  color: #78849a;
}
.chat-message-row.is-mine .chat-message-meta {
  flex-direction: row-reverse;
}
.chat-sender-name {
  font-weight: 500;
  color: #4f5d78;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 200px;
}
.chat-message-time {
  flex-shrink: 0;
  font-size: 11px;
  color: #9ba5b6;
}
.chat-message-stack {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
  max-width: 100%;
  min-width: 0;
}
.chat-message-row.is-mine .chat-message-stack {
  align-items: flex-end;
}
.chat-bubble {
  color: #20304b;
  background: #f2f5fa;
  border: 1px solid #e6ebf4;
  padding: 10px 14px;
  border-radius: 4px 14px 14px 14px;
  max-width: 100%;
  min-width: 0;
  font-size: 14px;
  line-height: 1.55;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  word-break: break-word;
}
.chat-bubble.is-mine {
  background: #eaf1ff;
  border-color: #d6e4ff;
  border-radius: 14px 4px 14px 14px;
}
.chat-bubble.is-placeholder {
  color: #65718a;
  font-style: italic;
}
.chat-attachments-slot {
  max-width: 100%;
  min-width: 0;
}
.chat-source-link {
  display: inline-flex;
  align-items: center;
  font-size: 11px;
  color: #5b78c7;
  background: #f5f8ff;
  border: 1px solid #e2ebff;
  padding: 2px 8px;
  border-radius: 999px;
}
.chat-source-link:hover {
  background: #eaf1ff;
  color: #234ec0;
}
@media (max-width: 760px) {
  .chat-avatar {
    width: 32px;
    height: 32px;
    font-size: 13px;
  }
  .chat-message-body {
    max-width: calc(100% - 42px);
  }
  .chat-sender-name {
    max-width: 140px;
  }
  .chat-bubble {
    padding: 9px 12px;
  }
}
</style>
