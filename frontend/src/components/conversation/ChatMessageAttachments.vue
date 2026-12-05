<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { computeAttachmentBoxSize, sortMessageAttachments } from '@/utils/chat-scroll'
import type { AttachmentLoadEntry } from '@/composables/useConversationAttachmentLoader'
import type { MessageAttachment } from '@/types/conversation'

export interface MessageAttachmentLoaderView {
  getEntry: (attachmentId: number) => AttachmentLoadEntry
  requestLoad: (attachmentId: number) => void
  retryLoad: (attachmentId: number) => boolean
  markDecodeError: (attachmentId: number) => void
}

const props = defineProps<{
  attachments: readonly MessageAttachment[]
  messageId: number
  loader: MessageAttachmentLoaderView
  scrollRoot?: HTMLElement | null
}>()

const emit = defineEmits<{
  preview: [payload: { attachments: MessageAttachment[]; index: number }]
}>()

const gridRef = ref<HTMLElement>()
const hasEnteredViewport = ref(false)
let observer: IntersectionObserver | undefined

const orderedAttachments = computed(() => sortMessageAttachments(props.attachments))
const isSingle = computed(() => orderedAttachments.value.length === 1)

function tileStyle(attachment: MessageAttachment) {
  const box = computeAttachmentBoxSize(attachment.width, attachment.height, isSingle.value)
  if (isSingle.value) {
    return {
      width: `${box.width}px`,
      maxWidth: '100%',
      aspectRatio: box.aspectRatio,
    }
  }
  return {
    aspectRatio: box.aspectRatio,
  }
}

function requestVisibleAttachments() {
  for (const attachment of orderedAttachments.value) {
    props.loader.requestLoad(attachment.id)
  }
}

function setupObserver() {
  observer?.disconnect()
  observer = undefined
  if (hasEnteredViewport.value) {
    requestVisibleAttachments()
    return
  }
  const el = gridRef.value
  if (!el) return
  if (typeof IntersectionObserver === 'undefined') {
    hasEnteredViewport.value = true
    requestVisibleAttachments()
    return
  }
  observer = new IntersectionObserver(
    (entries) => {
      if (entries.some((entry) => entry.isIntersecting)) {
        hasEnteredViewport.value = true
        requestVisibleAttachments()
        observer?.disconnect()
        observer = undefined
      }
    },
    {
      root: props.scrollRoot ?? null,
      rootMargin: '240px 0px',
      threshold: 0.01,
    },
  )
  observer.observe(el)
}

watch(
  [gridRef, () => props.scrollRoot],
  () => {
    setupObserver()
  },
  { flush: 'post', immediate: true },
)

watch(
  () => orderedAttachments.value.map((item) => item.id).join(','),
  () => {
    if (hasEnteredViewport.value) {
      requestVisibleAttachments()
    } else {
      setupObserver()
    }
  },
  { flush: 'post' },
)

onScopeDispose(() => {
  observer?.disconnect()
  observer = undefined
})

function openPreview(index: number) {
  emit('preview', {
    attachments: orderedAttachments.value,
    index,
  })
}

function retryAttachment(attachmentId: number) {
  props.loader.retryLoad(attachmentId)
}
</script>

<template>
  <div
    ref="gridRef"
    class="chat-attachment-grid"
    :class="{
      'is-single': isSingle,
      'is-pair': orderedAttachments.length === 2 || orderedAttachments.length === 4,
    }"
    :data-message-attachments="messageId"
  >
    <div
      v-for="(attachment, index) in orderedAttachments"
      :key="attachment.id"
      class="chat-attachment-tile"
      :class="`is-${loader.getEntry(attachment.id).status}`"
      :style="tileStyle(attachment)"
      :data-attachment-id="attachment.id"
      :data-attachment-status="loader.getEntry(attachment.id).status"
    >
      <button
        v-if="
          loader.getEntry(attachment.id).status === 'loaded' &&
          loader.getEntry(attachment.id).objectUrl
        "
        type="button"
        class="chat-attachment-trigger"
        :aria-label="`放大查看图片 ${attachment.originalName || `#${attachment.id}`}`"
        @click="openPreview(index)"
      >
        <img
          :src="loader.getEntry(attachment.id).objectUrl!"
          :alt="attachment.originalName || `图片 #${attachment.id}`"
          class="chat-attachment-img"
          decoding="async"
          @error="loader.markDecodeError(attachment.id)"
        />
      </button>

      <div
        v-else-if="loader.getEntry(attachment.id).status === 'error'"
        class="chat-attachment-error"
        role="alert"
      >
        <span class="chat-attachment-error-text">
          {{ loader.getEntry(attachment.id).error || '图片加载失败' }}
        </span>
        <button
          type="button"
          class="chat-attachment-retry-btn"
          @click.stop="retryAttachment(attachment.id)"
        >
          重试
        </button>
      </div>

      <div v-else class="chat-attachment-loading" role="status">
        <span class="chat-attachment-loading-text">加载图片中…</span>
      </div>
    </div>
  </div>
</template>

<style scoped>
.chat-attachment-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(84px, 112px));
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
.chat-attachment-tile {
  position: relative;
  border-radius: 10px;
  overflow: hidden;
  border: 1px solid #dce4f2;
  background: #f4f7fc;
  max-width: 100%;
}
.chat-attachment-tile.is-error {
  border-style: dashed;
  border-color: #eabdc3;
  background: #fff7f8;
}
.chat-attachment-trigger {
  display: block;
  width: 100%;
  height: 100%;
  padding: 0;
  border: 0;
  background: transparent;
  cursor: zoom-in;
}
.chat-attachment-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
  transition: transform 0.18s ease;
}
.chat-attachment-trigger:hover .chat-attachment-img {
  transform: scale(1.02);
}
.chat-attachment-loading {
  width: 100%;
  height: 100%;
  display: grid;
  place-items: center;
  padding: 8px;
  background: linear-gradient(90deg, #f2f5fb 25%, #e8eef8 50%, #f2f5fb 75%);
  background-size: 200% 100%;
  animation: chat-image-shimmer 1.4s ease infinite;
}
.chat-attachment-loading-text {
  font-size: 11px;
  color: #65718a;
  text-align: center;
}
.chat-attachment-error {
  width: 100%;
  height: 100%;
  padding: 8px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  text-align: center;
}
.chat-attachment-error-text {
  font-size: 11px;
  line-height: 1.35;
  color: #a62534;
}
.chat-attachment-retry-btn {
  border: 1px solid #e4adb5;
  background: #fff;
  color: #a62534;
  font-size: 11px;
  font-weight: 600;
  padding: 2px 9px;
  border-radius: 999px;
  cursor: pointer;
}
.chat-attachment-retry-btn:hover {
  background: #fff0f2;
}
@keyframes chat-image-shimmer {
  0% {
    background-position: 200% 0;
  }
  100% {
    background-position: -200% 0;
  }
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
