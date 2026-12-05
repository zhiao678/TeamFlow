<script setup lang="ts">
import { computed, ref } from 'vue'
import { formatFileSize } from '@/utils/chat-scroll'
import {
  IMAGE_FILE_ACCEPT,
  MAX_IMAGE_ATTACHMENTS,
  MAX_TOTAL_IMAGE_BYTES,
} from '@/utils/chat-attachments'
import type { ImageDraftItem } from '@/composables/useImageAttachmentsDraft'

const props = withDefaults(
  defineProps<{
    items: readonly ImageDraftItem[]
    totalBytes: number
    validationNotice: string
    locked: boolean
    canUpload?: boolean
    compact?: boolean
  }>(),
  {
    canUpload: true,
    compact: false,
  },
)

const emit = defineEmits<{
  remove: [localId: string]
  retry: [localId: string]
  reupload: [localId: string]
  replace: [localId: string, file: File]
  clear: []
  dismissNotice: []
  preview: [index: number]
}>()

const replaceInputRef = ref<HTMLInputElement>()
const replacingLocalId = ref<string | null>(null)

const uploadingCount = computed(
  () =>
    props.items.filter((item) => item.status === 'queued' || item.status === 'uploading').length,
)
const failedCount = computed(() => props.items.filter((item) => item.status === 'failed').length)
const formattedTotalSize = computed(() => formatFileSize(props.totalBytes) || '0 B')
const maxTotalLabel = computed(() => formatFileSize(MAX_TOTAL_IMAGE_BYTES) || '30.0 MB')

const statusSummary = computed(() => {
  if (!props.items.length) return ''
  if (uploadingCount.value > 0) {
    return `正在上传 ${uploadingCount.value} 张，上传完成后可发送`
  }
  if (failedCount.value > 0) {
    return `${failedCount.value} 张上传失败，请重试、替换或移除后再发送`
  }
  return '全部已上传，可直接发送'
})

const summaryTone = computed(() => {
  if (uploadingCount.value > 0) return 'is-uploading'
  if (failedCount.value > 0) return 'is-failed'
  return 'is-ready'
})

function triggerReplace(item: ImageDraftItem) {
  if (props.locked || !props.canUpload || item.status === 'uploading') return
  replacingLocalId.value = item.localId
  if (replaceInputRef.value) {
    replaceInputRef.value.value = ''
    replaceInputRef.value.click()
  }
}

function onReplaceSelected(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  const localId = replacingLocalId.value
  input.value = ''
  replacingLocalId.value = null
  if (!file || !localId) return
  emit('replace', localId, file)
}

function handleRetryClick(item: ImageDraftItem) {
  if (props.locked || !props.canUpload || item.status !== 'failed') return
  if (item.needsNewUploadId) {
    emit('reupload', item.localId)
  } else {
    emit('retry', item.localId)
  }
}
</script>

<template>
  <div class="draft-bar" :class="{ 'is-compact': compact }" data-testid="chat-image-draft-bar">
    <input
      ref="replaceInputRef"
      type="file"
      class="draft-hidden-input"
      :accept="IMAGE_FILE_ACCEPT"
      aria-hidden="true"
      tabindex="-1"
      @change="onReplaceSelected"
    />

    <div v-if="validationNotice" class="draft-notice" role="alert">
      <span class="draft-notice-text">{{ validationNotice }}</span>
      <button
        type="button"
        class="draft-notice-close"
        aria-label="关闭图片提示"
        @click="emit('dismissNotice')"
      >
        知道了
      </button>
    </div>

    <template v-if="items.length > 0">
      <div class="draft-header">
        <div class="draft-summary">
          <span class="draft-count">
            已选 {{ items.length }} / {{ MAX_IMAGE_ATTACHMENTS }} 张 · {{ formattedTotalSize }} /
            {{ maxTotalLabel }}
          </span>
          <span class="draft-state-pill" :class="summaryTone" role="status">
            {{ statusSummary }}
          </span>
        </div>
        <button type="button" class="draft-clear-btn" :disabled="locked" @click="emit('clear')">
          清空图片
        </button>
      </div>

      <ul class="draft-grid" aria-label="待发送图片草稿">
        <li
          v-for="(item, index) in items"
          :key="item.localId"
          class="draft-card"
          :class="`is-${item.status}`"
          :data-draft-status="item.status"
          :data-client-upload-id="item.clientUploadId"
        >
          <div class="draft-thumb-wrap">
            <button
              type="button"
              class="draft-thumb-btn"
              :aria-label="`预览待发送图片 ${item.fileName}`"
              @click="emit('preview', index)"
            >
              <img :src="item.previewUrl" :alt="item.fileName" class="draft-thumb-img" />
            </button>

            <button
              type="button"
              class="draft-remove-btn"
              :disabled="locked"
              :aria-label="`移除图片 ${item.fileName}`"
              title="移除图片"
              @click="emit('remove', item.localId)"
            >
              ×
            </button>

            <div
              v-if="item.status === 'queued' || item.status === 'uploading'"
              class="draft-overlay"
              role="status"
            >
              <span>{{ item.status === 'uploading' ? '上传中…' : '等待上传' }}</span>
            </div>
          </div>

          <div class="draft-footer">
            <span class="draft-name" :title="item.fileName">{{ item.fileName }}</span>

            <div v-if="item.status === 'uploaded'" class="draft-meta-row">
              <span class="draft-badge is-ready">已上传</span>
              <button
                type="button"
                class="draft-inline-btn"
                :disabled="locked || !canUpload"
                @click="triggerReplace(item)"
              >
                替换
              </button>
            </div>

            <div v-else-if="item.status === 'failed'" class="draft-failed-area">
              <span class="draft-error-text" :title="item.error">{{ item.error }}</span>
              <div class="draft-actions">
                <button
                  type="button"
                  class="draft-inline-btn is-danger"
                  :disabled="locked || !canUpload"
                  @click="handleRetryClick(item)"
                >
                  {{ item.needsNewUploadId ? '重新上传' : '重试' }}
                </button>
                <button
                  type="button"
                  class="draft-inline-btn"
                  :disabled="locked || !canUpload"
                  @click="triggerReplace(item)"
                >
                  替换
                </button>
              </div>
            </div>

            <div v-else class="draft-meta-row">
              <span class="draft-badge is-uploading">
                {{ item.status === 'uploading' ? '上传中' : '排队中' }}
              </span>
              <span class="draft-size">{{ formatFileSize(item.sizeBytes) }}</span>
            </div>
          </div>
        </li>
      </ul>
    </template>
  </div>
</template>

<style scoped>
.draft-bar {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
}
.draft-hidden-input {
  display: none;
}
.draft-notice {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 6px 10px;
  border-radius: 8px;
  background: #fff5f5;
  border: 1px solid #f4cdd2;
  color: #a62534;
  font-size: 12px;
}
.draft-notice-text {
  min-width: 0;
  overflow-wrap: anywhere;
}
.draft-notice-close {
  flex-shrink: 0;
  border: 0;
  background: transparent;
  color: #a62534;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  padding: 2px 6px;
  border-radius: 4px;
}
.draft-notice-close:hover {
  background: #fde4e7;
}
.draft-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}
.draft-summary {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
  font-size: 12px;
}
.draft-count {
  color: #4f5d78;
  font-weight: 500;
}
.draft-state-pill {
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 500;
}
.draft-state-pill.is-uploading {
  background: #edf3ff;
  color: #2b5be0;
}
.draft-state-pill.is-failed {
  background: #fff0f1;
  color: #bf303f;
}
.draft-state-pill.is-ready {
  background: #edf9f1;
  color: #1f7a3f;
}
.draft-clear-btn {
  border: 1px solid #dce3ef;
  background: #fff;
  color: #4f5d78;
  font-size: 12px;
  padding: 2px 9px;
  border-radius: 6px;
  cursor: pointer;
}
.draft-clear-btn:hover:not(:disabled) {
  background: #f5f7fb;
  color: #20304b;
}
.draft-clear-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
.draft-grid {
  list-style: none;
  margin: 0;
  padding: 2px 0;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  max-height: 164px;
  overflow-y: auto;
  overflow-x: hidden;
}
.draft-bar.is-compact .draft-grid {
  flex-wrap: nowrap;
  max-height: 118px;
  overflow-y: hidden;
  overflow-x: auto;
}
.draft-card {
  width: 112px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid #dce3ef;
  border-radius: 8px;
  background: #fbfcfe;
  overflow: hidden;
}
.draft-card.is-failed {
  border-color: #f1bcc3;
  background: #fff8f8;
}
.draft-card.is-uploaded {
  border-color: #cde3d4;
}
.draft-thumb-wrap {
  position: relative;
  width: 100%;
  height: 70px;
  background: #edf1f8;
  overflow: hidden;
}
.draft-bar.is-compact .draft-thumb-wrap {
  height: 54px;
}
.draft-thumb-btn {
  display: block;
  width: 100%;
  height: 100%;
  padding: 0;
  border: 0;
  background: transparent;
  cursor: zoom-in;
}
.draft-thumb-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}
.draft-remove-btn {
  position: absolute;
  top: 4px;
  right: 4px;
  width: 20px;
  height: 20px;
  border: 0;
  border-radius: 50%;
  background: rgba(20, 30, 48, 0.72);
  color: #fff;
  font-size: 14px;
  line-height: 1;
  display: grid;
  place-items: center;
  cursor: pointer;
  padding: 0;
}
.draft-remove-btn:hover:not(:disabled) {
  background: rgba(191, 48, 63, 0.92);
}
.draft-remove-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
.draft-overlay {
  position: absolute;
  inset: 0;
  background: rgba(24, 38, 64, 0.56);
  color: #fff;
  font-size: 11px;
  font-weight: 500;
  display: grid;
  place-items: center;
  pointer-events: none;
}
.draft-footer {
  padding: 5px 6px;
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}
.draft-name {
  font-size: 11px;
  color: #33425c;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.draft-meta-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
  font-size: 11px;
}
.draft-badge {
  font-size: 10px;
  font-weight: 600;
  padding: 0 5px;
  border-radius: 4px;
}
.draft-badge.is-ready {
  background: #e7f6ec;
  color: #1f7a3f;
}
.draft-badge.is-uploading {
  background: #e8efff;
  color: #2b5be0;
}
.draft-size {
  font-size: 10px;
  color: #78849a;
  white-space: nowrap;
}
.draft-failed-area {
  display: flex;
  flex-direction: column;
  gap: 3px;
}
.draft-error-text {
  font-size: 10px;
  line-height: 1.3;
  color: #bf303f;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.draft-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}
.draft-inline-btn {
  border: 0;
  background: transparent;
  padding: 0;
  font-size: 11px;
  font-weight: 600;
  color: #386cf4;
  cursor: pointer;
}
.draft-inline-btn.is-danger {
  color: #bf303f;
}
.draft-inline-btn:hover:not(:disabled) {
  text-decoration: underline;
}
.draft-inline-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
@media (max-width: 760px) {
  .draft-grid {
    max-height: 132px;
    gap: 6px;
  }
  .draft-card {
    width: 100px;
  }
  .draft-thumb-wrap {
    height: 62px;
  }
}
</style>
