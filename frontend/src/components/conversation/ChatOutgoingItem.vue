<script setup lang="ts">
import { computed } from 'vue'
import { getAvatarInitial } from '@/utils/chat-scroll'
import type { OutgoingMessage } from '@/composables/useConversation'

export interface OutgoingAttachmentPreview {
  id: number
  url: string
  name: string
}

const props = defineProps<{
  item: OutgoingMessage
  senderDisplayName: string
  sendingLocked: boolean
  canSend: boolean
  attachmentPreviews?: readonly OutgoingAttachmentPreview[]
}>()

const emit = defineEmits<{
  retry: [item: OutgoingMessage]
}>()

const displayName = computed(() => props.senderDisplayName.trim() || '我')
const avatarChar = computed(() => getAvatarInitial(displayName.value))
const attachmentCount = computed(() => props.item.input.attachmentIds?.length ?? 0)
const hasPreviewThumbs = computed(
  () =>
    attachmentCount.value > 0 && (props.attachmentPreviews?.length ?? 0) === attachmentCount.value,
)
const hasText = computed(() => props.item.input.content.trim().length > 0)
</script>

<template>
  <article
    class="chat-outgoing-row"
    :class="{ 'is-failed': item.state === 'failed' }"
    :data-client-message-id="item.input.clientMessageId"
  >
    <span class="chat-avatar is-mine" aria-hidden="true">{{ avatarChar }}</span>
    <div class="chat-outgoing-body">
      <header class="chat-outgoing-meta">
        <span class="chat-sender-name">{{ displayName }}</span>
        <span v-if="item.state === 'sending'" class="chat-state-tag is-sending">发送中</span>
        <span v-else class="chat-state-tag is-failed">发送失败</span>
      </header>
      <div class="chat-outgoing-stack">
        <p
          v-if="hasText"
          class="chat-bubble is-mine"
          :class="{ 'is-sending': item.state === 'sending', 'is-failed': item.state === 'failed' }"
        >
          {{ item.input.content }}
        </p>
        <div
          v-if="hasPreviewThumbs"
          class="chat-outgoing-thumbs"
          :class="{ 'is-sending': item.state === 'sending', 'is-failed': item.state === 'failed' }"
        >
          <img
            v-for="preview in attachmentPreviews"
            :key="preview.id"
            :src="preview.url"
            :alt="preview.name"
            class="chat-outgoing-thumb"
          />
        </div>
        <p v-else-if="attachmentCount > 0" class="chat-attachment-hint">
          附带 {{ attachmentCount }} 张图片
        </p>
      </div>
      <RouterLink
        v-if="item.input.sourceRecruitmentId"
        :to="`/recruitments/${item.input.sourceRecruitmentId}`"
        class="chat-source-link"
        >来源招募 #{{ item.input.sourceRecruitmentId }}</RouterLink
      >
      <p v-if="item.state === 'sending'" class="outgoing-status" role="status">正在发送…</p>
      <div v-else class="outgoing-failed-box" role="alert">
        <p class="form-error">发送未确认：{{ item.error }}</p>
        <el-button
          size="small"
          type="danger"
          plain
          :disabled="sendingLocked || !canSend"
          @click="emit('retry', item)"
          >原消息重试</el-button
        >
      </div>
    </div>
  </article>
</template>

<style scoped>
.chat-outgoing-row {
  display: flex;
  flex-direction: row-reverse;
  align-items: flex-start;
  gap: 10px;
  margin-bottom: 16px;
  min-width: 0;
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
  background: #e4edff;
  color: #2b5be0;
  user-select: none;
}
.chat-outgoing-body {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 4px;
  min-width: 0;
  max-width: min(74%, 580px);
}
.chat-outgoing-meta {
  display: flex;
  flex-direction: row-reverse;
  align-items: center;
  gap: 8px;
  font-size: 12px;
}
.chat-sender-name {
  font-weight: 500;
  color: #4f5d78;
}
.chat-state-tag {
  font-size: 11px;
  padding: 1px 7px;
  border-radius: 999px;
}
.chat-state-tag.is-sending {
  background: #edf3ff;
  color: #386cf4;
}
.chat-state-tag.is-failed {
  background: #fff0f1;
  color: #bf303f;
}
.chat-outgoing-stack {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 6px;
  max-width: 100%;
  min-width: 0;
}
.chat-bubble {
  color: #20304b;
  background: #eaf1ff;
  border: 1px solid #d6e4ff;
  padding: 10px 14px;
  border-radius: 14px 4px 14px 14px;
  max-width: 100%;
  min-width: 0;
  font-size: 14px;
  line-height: 1.55;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  word-break: break-word;
}
.chat-bubble.is-sending {
  opacity: 0.78;
}
.chat-bubble.is-failed {
  background: #fff6f6;
  border-color: #f3c4c9;
}
.chat-outgoing-thumbs {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 6px;
  max-width: 100%;
}
.chat-outgoing-thumbs.is-sending {
  opacity: 0.78;
}
.chat-outgoing-thumb {
  width: 64px;
  height: 64px;
  object-fit: cover;
  border-radius: 8px;
  border: 1px solid #d6e4ff;
  background: #edf1f8;
  display: block;
}
.chat-outgoing-thumbs.is-failed .chat-outgoing-thumb {
  border-color: #f3c4c9;
}
.chat-attachment-hint {
  font-size: 12px;
  color: #4f5d78;
  background: #f5f8ff;
  border: 1px dashed #c8d5ec;
  padding: 6px 10px;
  border-radius: 8px;
}
.chat-source-link {
  font-size: 11px;
  color: #5b78c7;
  background: #f5f8ff;
  border: 1px solid #e2ebff;
  padding: 2px 8px;
  border-radius: 999px;
}
.outgoing-status {
  font-size: 12px;
  color: #5880e8;
}
.outgoing-failed-box {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 2px;
}
.outgoing-failed-box .form-error {
  font-size: 12px;
}
@media (max-width: 760px) {
  .chat-avatar {
    width: 32px;
    height: 32px;
    font-size: 13px;
  }
  .chat-outgoing-body {
    max-width: calc(100% - 42px);
  }
}
</style>
