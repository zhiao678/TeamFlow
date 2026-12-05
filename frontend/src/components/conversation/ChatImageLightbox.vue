<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from 'vue'
import { formatFileSize } from '@/utils/chat-scroll'
import type { MessageAttachmentLoaderView } from './ChatMessageAttachments.vue'

export interface LightboxSlide {
  key: string
  name: string
  attachmentId?: number
  localUrl?: string
  width?: number
  height?: number
  sizeBytes?: number
}

const props = defineProps<{
  open: boolean
  slides: readonly LightboxSlide[]
  index: number
  loader?: MessageAttachmentLoaderView
}>()

const emit = defineEmits<{
  close: []
  'update:index': [index: number]
}>()

const zoomScale = ref(1)

const safeIndex = computed(() => {
  if (!props.slides.length) return 0
  return Math.min(Math.max(0, props.index), props.slides.length - 1)
})

const currentSlide = computed(() => props.slides[safeIndex.value] ?? null)

const remoteEntry = computed(() => {
  const slide = currentSlide.value
  if (!slide?.attachmentId || !props.loader) return null
  return props.loader.getEntry(slide.attachmentId)
})

const imageUrl = computed(() => {
  const slide = currentSlide.value
  if (!slide) return null
  if (slide.localUrl) return slide.localUrl
  return remoteEntry.value?.status === 'loaded' ? remoteEntry.value.objectUrl : null
})

const loadError = computed(() => {
  const slide = currentSlide.value
  if (!slide || slide.localUrl) return ''
  return remoteEntry.value?.status === 'error' ? remoteEntry.value.error || '图片加载失败' : ''
})

const isLoading = computed(() => {
  const slide = currentSlide.value
  if (!slide || slide.localUrl) return false
  const status = remoteEntry.value?.status
  return status === 'idle' || status === 'queued' || status === 'loading'
})

const metaSummary = computed(() => {
  const slide = currentSlide.value
  if (!slide) return ''
  const parts: string[] = []
  if (slide.width && slide.height) parts.push(`${slide.width} × ${slide.height}`)
  const size = formatFileSize(slide.sizeBytes)
  if (size) parts.push(size)
  return parts.join(' · ')
})

const canPrev = computed(() => safeIndex.value > 0)
const canNext = computed(() => safeIndex.value < props.slides.length - 1)

function prev() {
  if (!canPrev.value) return
  emit('update:index', safeIndex.value - 1)
}

function next() {
  if (!canNext.value) return
  emit('update:index', safeIndex.value + 1)
}

function zoomIn() {
  zoomScale.value = Math.min(3, Number((zoomScale.value + 0.5).toFixed(2)))
}

function zoomOut() {
  zoomScale.value = Math.max(0.5, Number((zoomScale.value - 0.5).toFixed(2)))
}

function resetZoom() {
  zoomScale.value = 1
}

function retryCurrent() {
  const id = currentSlide.value?.attachmentId
  if (!id || !props.loader) return
  props.loader.retryLoad(id)
}

function onImageError() {
  const id = currentSlide.value?.attachmentId
  if (id && props.loader) {
    props.loader.markDecodeError(id)
  }
}

function onKeydown(event: KeyboardEvent) {
  if (!props.open) return
  if (event.key === 'Escape') {
    event.preventDefault()
    emit('close')
  } else if (event.key === 'ArrowLeft') {
    event.preventDefault()
    prev()
  } else if (event.key === 'ArrowRight') {
    event.preventDefault()
    next()
  }
}

watch(
  [() => props.open, currentSlide],
  ([open, slide]) => {
    zoomScale.value = 1
    if (open && slide?.attachmentId && props.loader) {
      props.loader.requestLoad(slide.attachmentId)
    }
  },
  { immediate: true },
)

watch(
  () => props.open,
  (open) => {
    if (open) {
      window.addEventListener('keydown', onKeydown)
    } else {
      window.removeEventListener('keydown', onKeydown)
    }
  },
  { immediate: true },
)

onScopeDispose(() => {
  window.removeEventListener('keydown', onKeydown)
})
</script>

<template>
  <Teleport to="body">
    <div
      v-if="open && currentSlide"
      class="lightbox-backdrop"
      role="dialog"
      aria-modal="true"
      aria-label="图片放大预览"
      data-testid="chat-image-lightbox"
      @click.self="emit('close')"
    >
      <header class="lightbox-toolbar">
        <div class="lightbox-info">
          <span class="lightbox-title" :title="currentSlide.name">{{ currentSlide.name }}</span>
          <span v-if="metaSummary" class="lightbox-meta">{{ metaSummary }}</span>
          <span v-if="slides.length > 1" class="lightbox-counter">
            {{ safeIndex + 1 }} / {{ slides.length }}
          </span>
        </div>

        <div class="lightbox-controls">
          <button
            type="button"
            class="lightbox-btn"
            aria-label="缩小"
            :disabled="zoomScale <= 0.5"
            @click="zoomOut"
          >
            -
          </button>
          <button type="button" class="lightbox-btn" aria-label="重置缩放" @click="resetZoom">
            {{ Math.round(zoomScale * 100) }}%
          </button>
          <button
            type="button"
            class="lightbox-btn"
            aria-label="放大"
            :disabled="zoomScale >= 3"
            @click="zoomIn"
          >
            +
          </button>
          <button
            type="button"
            class="lightbox-btn is-close"
            aria-label="关闭预览"
            @click="emit('close')"
          >
            ×
          </button>
        </div>
      </header>

      <div class="lightbox-stage" @click.self="emit('close')">
        <button
          v-if="slides.length > 1"
          type="button"
          class="lightbox-nav is-prev"
          aria-label="上一张"
          :disabled="!canPrev"
          @click="prev"
        >
          ‹
        </button>

        <div class="lightbox-canvas" @click.self="emit('close')">
          <img
            v-if="imageUrl"
            :src="imageUrl"
            :alt="currentSlide.name"
            class="lightbox-img"
            :style="{ transform: `scale(${zoomScale})` }"
            @error="onImageError"
          />

          <div v-else-if="loadError" class="lightbox-state" role="alert">
            <p class="lightbox-error-text">{{ loadError }}</p>
            <button
              v-if="currentSlide.attachmentId"
              type="button"
              class="lightbox-retry-btn"
              @click="retryCurrent"
            >
              重新加载
            </button>
          </div>

          <div v-else-if="isLoading" class="lightbox-state" role="status">
            <p class="lightbox-loading-text">正在加载原图…</p>
          </div>
        </div>

        <button
          v-if="slides.length > 1"
          type="button"
          class="lightbox-nav is-next"
          aria-label="下一张"
          :disabled="!canNext"
          @click="next"
        >
          ›
        </button>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.lightbox-backdrop {
  position: fixed;
  inset: 0;
  z-index: 3000;
  background: rgba(15, 23, 38, 0.88);
  display: flex;
  flex-direction: column;
  color: #fff;
}
.lightbox-toolbar {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 18px;
  background: rgba(15, 23, 38, 0.72);
  border-bottom: 1px solid rgba(255, 255, 255, 0.12);
}
.lightbox-info {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex-wrap: wrap;
}
.lightbox-title {
  font-size: 14px;
  font-weight: 600;
  max-width: min(46vw, 360px);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.lightbox-meta,
.lightbox-counter {
  font-size: 12px;
  color: rgba(255, 255, 255, 0.76);
}
.lightbox-counter {
  background: rgba(255, 255, 255, 0.14);
  padding: 1px 8px;
  border-radius: 999px;
}
.lightbox-controls {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}
.lightbox-btn {
  min-width: 34px;
  height: 32px;
  padding: 0 10px;
  border: 1px solid rgba(255, 255, 255, 0.24);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.1);
  color: #fff;
  font-size: 13px;
  cursor: pointer;
}
.lightbox-btn:hover:not(:disabled) {
  background: rgba(255, 255, 255, 0.22);
}
.lightbox-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
.lightbox-btn.is-close {
  font-size: 20px;
  line-height: 1;
}
.lightbox-stage {
  position: relative;
  flex: 1;
  min-height: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 16px 56px;
}
.lightbox-canvas {
  width: 100%;
  height: 100%;
  overflow: auto;
  display: grid;
  place-items: center;
}
.lightbox-img {
  max-width: 100%;
  max-height: calc(100vh - 110px);
  object-fit: contain;
  border-radius: 6px;
  transition: transform 0.15s ease;
  transform-origin: center center;
  user-select: none;
}
.lightbox-nav {
  position: absolute;
  top: 50%;
  transform: translateY(-50%);
  width: 42px;
  height: 42px;
  border: 1px solid rgba(255, 255, 255, 0.24);
  border-radius: 50%;
  background: rgba(15, 23, 38, 0.72);
  color: #fff;
  font-size: 26px;
  line-height: 1;
  display: grid;
  place-items: center;
  cursor: pointer;
  z-index: 2;
}
.lightbox-nav.is-prev {
  left: 12px;
}
.lightbox-nav.is-next {
  right: 12px;
}
.lightbox-nav:hover:not(:disabled) {
  background: rgba(56, 108, 244, 0.86);
}
.lightbox-nav:disabled {
  opacity: 0.3;
  cursor: not-allowed;
}
.lightbox-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 20px 24px;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.1);
}
.lightbox-loading-text,
.lightbox-error-text {
  color: #fff;
  font-size: 14px;
}
.lightbox-retry-btn {
  border: 1px solid rgba(255, 255, 255, 0.45);
  background: rgba(255, 255, 255, 0.14);
  color: #fff;
  padding: 5px 14px;
  border-radius: 999px;
  font-size: 13px;
  cursor: pointer;
}
.lightbox-retry-btn:hover {
  background: rgba(255, 255, 255, 0.25);
}
@media (max-width: 760px) {
  .lightbox-toolbar {
    padding: 10px 12px;
  }
  .lightbox-meta {
    display: none;
  }
  .lightbox-stage {
    padding: 12px 44px;
  }
  .lightbox-nav {
    width: 34px;
    height: 34px;
    font-size: 22px;
  }
  .lightbox-nav.is-prev {
    left: 6px;
  }
  .lightbox-nav.is-next {
    right: 6px;
  }
}
</style>
