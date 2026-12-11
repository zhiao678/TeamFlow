<script setup lang="ts">
import { computed } from 'vue'
import {
  computeAttachmentBoxSize,
  formatFileSize,
  sortMessageAttachments,
} from '@/utils/chat-scroll'
import type { MessageAttachment } from '@/types/conversation'

const props = defineProps<{
  attachments: readonly MessageAttachment[]
  messageId: number
}>()

const orderedAttachments = computed(() => sortMessageAttachments(props.attachments))
const isSingle = computed(() => orderedAttachments.value.length === 1)

function tileStyle(attachment: MessageAttachment) {
  const box = computeAttachmentBoxSize(attachment.width, attachment.height, isSingle.value)
  if (isSingle.value) {
    return {
      width: `min(100%, ${box.width}px)`,
      aspectRatio: box.aspectRatio,
    }
  }
  return {
    aspectRatio: box.aspectRatio,
  }
}
</script>

<template>
  <div
    class="chat-attachment-grid"
    :class="{
      'is-single': isSingle,
      'is-pair': orderedAttachments.length === 2 || orderedAttachments.length === 4,
    }"
    :data-message-attachments="messageId"
  >
    <slot :attachments="orderedAttachments" :message-id="messageId">
      <div
        v-for="attachment in orderedAttachments"
        :key="attachment.id"
        class="chat-attachment-box"
        :style="tileStyle(attachment)"
      >
        <div class="chat-attachment-inner">
          <span class="chat-attachment-badge">图片</span>
          <span class="chat-attachment-name" :title="attachment.originalName || '图片附件'">
            {{ attachment.originalName || `图片 #${attachment.id}` }}
          </span>
          <span v-if="attachment.width > 0 && attachment.height > 0" class="chat-attachment-meta">
            {{ attachment.width }} × {{ attachment.height }}
            <template v-if="formatFileSize(attachment.sizeBytes)">
              · {{ formatFileSize(attachment.sizeBytes) }}
            </template>
          </span>
        </div>
      </div>
    </slot>
  </div>
</template>

<style scoped>
.chat-attachment-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(82px, 112px));
  gap: 6px;
  max-width: 100%;
}
.chat-attachment-grid.is-single {
  display: block;
  max-width: 100%;
}
.chat-attachment-grid.is-pair {
  grid-template-columns: repeat(2, minmax(92px, 128px));
}
.chat-attachment-box {
  border: 1px dashed #c8d5ec;
  border-radius: 10px;
  background: #f6f9ff;
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: center;
  max-width: 100%;
}
.chat-attachment-inner {
  padding: 10px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 4px;
  text-align: center;
  min-width: 0;
  width: 100%;
}
.chat-attachment-badge {
  font-size: 11px;
  font-weight: 600;
  color: #386cf4;
  background: #e8efff;
  padding: 2px 8px;
  border-radius: 999px;
}
.chat-attachment-name {
  font-size: 12px;
  color: #33425c;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.chat-attachment-meta {
  font-size: 11px;
  color: #78849a;
}
@media (max-width: 760px) {
  .chat-attachment-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
  .chat-attachment-grid.is-pair {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
