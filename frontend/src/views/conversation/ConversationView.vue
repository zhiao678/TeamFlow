<script setup lang="ts">
import { computed, nextTick, onMounted, onScopeDispose, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useConversationsStore } from '@/stores/conversations'
import { useConversation, type OutgoingMessage } from '@/composables/useConversation'
import { useImageAttachmentsDraft } from '@/composables/useImageAttachmentsDraft'
import { useConversationAttachmentLoader } from '@/composables/useConversationAttachmentLoader'
import { teamRoutePath } from '@/router/team-routes'
import { createMessageDraft } from '@/utils/conversation-messages'
import { countMessagesAfter, getMessageDateKey, isNearBottom } from '@/utils/chat-scroll'
import {
  IMAGE_FILE_ACCEPT,
  MAX_IMAGE_ATTACHMENTS,
  sameAttachmentIds,
} from '@/utils/chat-attachments'
import ChatMessageItem from '@/components/conversation/ChatMessageItem.vue'
import ChatOutgoingItem, {
  type OutgoingAttachmentPreview,
} from '@/components/conversation/ChatOutgoingItem.vue'
import ChatComposer from '@/components/conversation/ChatComposer.vue'
import ChatImageDraftBar from '@/components/conversation/ChatImageDraftBar.vue'
import ChatMessageAttachments from '@/components/conversation/ChatMessageAttachments.vue'
import ChatImageLightbox, {
  type LightboxSlide,
} from '@/components/conversation/ChatImageLightbox.vue'
import type { MessageAttachment, SendMessageInput } from '@/types/conversation'

const route = useRoute(),
  auth = useAuthStore(),
  conversations = useConversationsStore()

const id = computed(() => (/^\d+$/.test(String(route.params.id)) ? Number(route.params.id) : NaN))
const scroller = ref<HTMLElement>()
const messageListRef = ref<HTMLElement>()

const atBottom = ref(true)
const documentVisible = ref(document.visibilityState === 'visible')
const visible = computed(() => atBottom.value && documentVisible.value)
const chat = useConversation(id, visible)

const content = ref('')
const formError = ref('')
const includeSource = ref(true)
const submittedDraft = ref<SendMessageInput>()

// 区分「进入会话时的未读」与「查看历史期间收到的新消息」
const entryUnreadCount = ref(0)
const entryUnreadDismissed = ref(false)
const initializedForLoad = ref(false)
const lastKnownMaxId = ref(0)
const newIncomingCount = ref(0)

// 记录历史浏览时的视口顶部锚点，用于在内容高度变化时稳定视口
let savedAnchorId: string | null = null
let savedAnchorOffset = 0
let listResizeObserver: ResizeObserver | undefined

// 移动端与软键盘视口适配
const narrowQuery = window.matchMedia('(max-width: 760px)')
const isNarrow = ref(narrowQuery.matches)
const viewportHeight = ref(window.visualViewport?.height ?? window.innerHeight)
const isKeyboardOpen = computed(
  () =>
    isNarrow.value &&
    (window.innerHeight - viewportHeight.value > 120 || viewportHeight.value <= 520),
)
const chatPageStyle = computed(() =>
  isNarrow.value
    ? { '--chat-viewport-height': `${Math.round(viewportHeight.value)}px` }
    : undefined,
)

const sourceId = computed(() => {
  const n = Number(route.query.sourceRecruitmentId)
  return Number.isSafeInteger(n) && n > 0 ? n : undefined
})
const composerSource = computed(() => (includeSource.value ? sourceId.value : undefined))
const isReadOnly = computed(() => chat.conversation.value?.status === 'READ_ONLY')
const isTeamConversation = computed(() => chat.conversation.value?.type === 'TEAM')
const title = computed(() =>
  isTeamConversation.value
    ? `队伍群 · 招募 #${chat.conversation.value?.recruitmentId}`
    : chat.conversation.value?.otherUserDisplayName || '聊天',
)
const currentUserName = computed(() => auth.user?.displayName || '我')
const hasContent = computed(() => chat.messages.value.length > 0 || chat.outgoing.value.length > 0)
const showJumpButton = computed(
  () =>
    !chat.loading.value &&
    !chat.error.value &&
    hasContent.value &&
    (!atBottom.value || newIncomingCount.value > 0),
)
const showEntryUnreadBanner = computed(
  () =>
    entryUnreadCount.value > 0 &&
    !entryUnreadDismissed.value &&
    !chat.loading.value &&
    !chat.error.value,
)
const { sending } = chat

const imageFileInputRef = ref<HTMLInputElement>()
const imageDraft = useImageAttachmentsDraft(id, {
  locked: sending,
  onUploadForbidden: () => chat.handleAttachmentUploadForbidden(),
  onUploadNotFound: () => {
    void chat.poll()
  },
  onConversationReadOnly: () => {
    void conversations.refresh()
  },
})
const attachmentLoader = useConversationAttachmentLoader(id, {
  onForbidden: (cause) => {
    closeLightbox()
    imageDraft.clear(true)
    chat.handleAttachmentReadForbidden(cause)
  },
})
const attachmentLoaderView = {
  getEntry: attachmentLoader.getEntry,
  requestLoad: attachmentLoader.requestLoad,
  retryLoad: attachmentLoader.retryLoad,
  markDecodeError: attachmentLoader.markDecodeError,
}

const showDraftBar = computed(
  () => imageDraft.hasItems.value || Boolean(imageDraft.validationNotice.value),
)
const canPickImages = computed(
  () => chat.canSend.value && !sending.value && imageDraft.remainingSlots.value > 0,
)

const lightboxOpen = ref(false)
const lightboxSlides = ref<LightboxSlide[]>([])
const lightboxIndex = ref(0)

function closeLightbox() {
  lightboxOpen.value = false
  lightboxSlides.value = []
  lightboxIndex.value = 0
}

function openAttachmentLightbox(payload: { attachments: MessageAttachment[]; index: number }) {
  if (!payload.attachments.length) return
  lightboxSlides.value = payload.attachments.map((attachment) => ({
    key: `att-${attachment.id}`,
    name: attachment.originalName || `图片 #${attachment.id}`,
    attachmentId: attachment.id,
    width: attachment.width,
    height: attachment.height,
    sizeBytes: attachment.sizeBytes,
  }))
  lightboxIndex.value = payload.index
  lightboxOpen.value = true
}

function openDraftLightbox(index: number) {
  if (!imageDraft.items.value.length) return
  lightboxSlides.value = imageDraft.items.value.map((item) => ({
    key: `draft-${item.localId}`,
    name: item.fileName,
    localUrl: item.previewUrl,
    width: item.attachment?.width,
    height: item.attachment?.height,
    sizeBytes: item.sizeBytes,
  }))
  lightboxIndex.value = index
  lightboxOpen.value = true
}

function triggerImagePicker() {
  if (!canPickImages.value) return
  if (imageFileInputRef.value) {
    imageFileInputRef.value.value = ''
    imageFileInputRef.value.click()
  }
}

function onImagesSelected(event: Event) {
  const input = event.target as HTMLInputElement
  const files = input.files
  if (!files?.length) return
  formError.value = ''
  imageDraft.addFiles(files)
  input.value = ''
}

function getOutgoingPreviews(item: OutgoingMessage): OutgoingAttachmentPreview[] {
  const ids = item.input.attachmentIds
  if (!ids?.length) return []
  const byId = new Map<number, OutgoingAttachmentPreview>()
  for (const draftItem of imageDraft.items.value) {
    if (draftItem.attachmentId !== null && draftItem.previewUrl) {
      byId.set(draftItem.attachmentId, {
        id: draftItem.attachmentId,
        url: draftItem.previewUrl,
        name: draftItem.fileName,
      })
    }
  }
  const previews: OutgoingAttachmentPreview[] = []
  for (const attachmentId of ids) {
    const matched = byId.get(attachmentId)
    if (!matched) return []
    previews.push(matched)
  }
  return previews
}

function captureTopVisibleAnchor(el: HTMLElement) {
  const containerRect = el.getBoundingClientRect()
  const nodes = el.querySelectorAll<HTMLElement>('[data-message-id]')
  for (const node of nodes) {
    const rect = node.getBoundingClientRect()
    if (rect.bottom > containerRect.top + 2) {
      return {
        id: node.dataset.messageId ?? null,
        offset: rect.top - containerRect.top,
      }
    }
  }
  return { id: null, offset: 0 }
}

function restoreAnchor(el: HTMLElement, anchorId: string | null, anchorOffset: number): boolean {
  if (!anchorId) return false
  const node = el.querySelector<HTMLElement>(`[data-message-id="${anchorId}"]`)
  if (!node) return false
  const currentOffset = node.getBoundingClientRect().top - el.getBoundingClientRect().top
  const delta = currentOffset - anchorOffset
  if (Math.abs(delta) > 0.5) {
    el.scrollTop += delta
  }
  return true
}

function checkScroll() {
  const el = scroller.value
  const nearBottom = el ? isNearBottom(el.scrollHeight, el.scrollTop, el.clientHeight) : true
  atBottom.value = nearBottom
  if (nearBottom) {
    savedAnchorId = null
    savedAnchorOffset = 0
    if (newIncomingCount.value > 0) newIncomingCount.value = 0
    if (documentVisible.value) {
      void chat.markVisibleRead()
    }
  } else if (el) {
    const anchor = captureTopVisibleAnchor(el)
    savedAnchorId = anchor.id
    savedAnchorOffset = anchor.offset
  }
}

async function scrollToBottom() {
  await nextTick()
  const el = scroller.value
  if (el) {
    el.scrollTop = el.scrollHeight
  }
  checkScroll()
}

function jumpToLatest() {
  newIncomingCount.value = 0
  atBottom.value = true
  void scrollToBottom()
}

/** 等一帧真实布局：Element Plus 按钮换成文本、字体与图片解码都可能晚于 nextTick。 */
function nextFrame(): Promise<void> {
  return new Promise((resolve) => {
    if (typeof requestAnimationFrame !== 'function') {
      resolve()
      return
    }
    requestAnimationFrame(() => requestAnimationFrame(() => resolve()))
  })
}

async function older() {
  const el = scroller.value
  if (!el || chat.historyLoading.value) return
  atBottom.value = false
  const conversationId = id.value
  const prevScrollHeight = el.scrollHeight
  const prevScrollTop = el.scrollTop
  const anchor = captureTopVisibleAnchor(el)
  await chat.loadOlder()
  await nextTick()
  if (conversationId !== id.value || !scroller.value) return
  const target = scroller.value
  savedAnchorId = anchor.id
  savedAnchorOffset = anchor.offset
  if (!restoreAnchor(target, anchor.id, anchor.offset)) {
    target.scrollTop = prevScrollTop + (target.scrollHeight - prevScrollHeight)
  }
  // 顶部「加载更早消息」按钮会在渲染后换成「已到历史消息起点」，高度变化会让
  // 首帧校正过的位置再偏一次；等布局稳定后按同一锚点补校正一次。
  await nextFrame()
  if (conversationId !== id.value || !scroller.value) return
  restoreAnchor(scroller.value, anchor.id, anchor.offset)
  checkScroll()
}

function reloadConversation() {
  initializedForLoad.value = false
  entryUnreadCount.value = 0
  entryUnreadDismissed.value = false
  newIncomingCount.value = 0
  lastKnownMaxId.value = 0
  savedAnchorId = null
  void chat.reload()
}

async function send() {
  if (sending.value || !chat.canSend.value) return
  formError.value = ''
  if (imageDraft.hasBlockingItems.value) {
    formError.value = imageDraft.hasFailed.value
      ? '存在上传失败的图片，请重试、替换或移除后再发送'
      : '请等待所选图片全部上传完成后再发送'
    return
  }
  try {
    const attachmentIds = imageDraft.uploadedAttachmentIds.value
    const effectiveContent = attachmentIds.length > 0 && !content.value.trim() ? '' : content.value
    const previous = submittedDraft.value
    const draft =
      previous &&
      previous.content === effectiveContent &&
      previous.sourceRecruitmentId === composerSource.value &&
      sameAttachmentIds(previous.attachmentIds, attachmentIds)
        ? previous
        : createMessageDraft(effectiveContent, composerSource.value, attachmentIds)
    submittedDraft.value = draft
    jumpToLatest()
    await chat.send(draft)
  } catch (cause) {
    formError.value = cause instanceof Error ? cause.message : '无法发送消息'
  }
}

function shouldShowDateDivider(index: number): boolean {
  const current = chat.messages.value[index]
  if (!current) return false
  const currentDate = getMessageDateKey(current.createdAt)
  if (!currentDate) return false
  if (index === 0) return true
  const previous = chat.messages.value[index - 1]
  return !previous || getMessageDateKey(previous.createdAt) !== currentDate
}

// 确认发送成功后清理匹配草稿，保留失败草稿与原 clientMessageId 重试语义
watch(
  () =>
    submittedDraft.value &&
    chat.messages.value.some(
      (row) =>
        row.senderId === auth.user?.id &&
        row.clientMessageId === submittedDraft.value?.clientMessageId,
    ),
  (confirmed) => {
    const draft = submittedDraft.value
    if (!confirmed || !draft) return
    const currentAttachmentIds = imageDraft.uploadedAttachmentIds.value
    const currentContent =
      currentAttachmentIds.length > 0 && !content.value.trim() ? '' : content.value
    if (
      currentContent === draft.content &&
      composerSource.value === draft.sourceRecruitmentId &&
      sameAttachmentIds(currentAttachmentIds, draft.attachmentIds)
    ) {
      content.value = ''
      if (draft.attachmentIds?.length) {
        imageDraft.clear(true)
      }
    }
    submittedDraft.value = undefined
  },
)

// 切换会话或切换登录身份时重置页面本地状态
watch(
  () => [route.params.id, auth.token],
  () => {
    closeLightbox()
    content.value = ''
    formError.value = ''
    includeSource.value = true
    atBottom.value = true
    submittedDraft.value = undefined
    initializedForLoad.value = false
    entryUnreadCount.value = 0
    entryUnreadDismissed.value = false
    newIncomingCount.value = 0
    lastKnownMaxId.value = 0
    savedAnchorId = null
  },
)

watch(
  () => chat.denied.value,
  (denied) => {
    if (!denied) return
    closeLightbox()
    imageDraft.clear(true)
    attachmentLoader.reset()
  },
)

// 初次加载或手动重新加载完成后：记录进入时未读并定位到最新消息
watch(
  () => chat.loading.value,
  async (loading) => {
    if (loading || chat.error.value) return
    if (!initializedForLoad.value) {
      initializedForLoad.value = true
      entryUnreadCount.value = chat.conversation.value?.unreadCount ?? 0
      entryUnreadDismissed.value = false
      lastKnownMaxId.value = chat.messages.value.at(-1)?.id ?? 0
      newIncomingCount.value = 0
      atBottom.value = true
      await scrollToBottom()
    }
  },
  { flush: 'post', immediate: true },
)

// 增量新消息到达：贴近底部时跟随滚动，查看历史时保持位置并提示新消息条数
watch(
  () => [chat.messages.value.at(-1)?.id ?? 0, chat.messages.value.length] as const,
  ([latestId]) => {
    if (chat.loading.value || !initializedForLoad.value) return
    if (latestId > lastKnownMaxId.value) {
      const added = countMessagesAfter(chat.messages.value, lastKnownMaxId.value)
      lastKnownMaxId.value = latestId
      if (atBottom.value && documentVisible.value) {
        newIncomingCount.value = 0
        void scrollToBottom()
      } else if (!atBottom.value) {
        newIncomingCount.value += added
      }
    }
  },
  { flush: 'post' },
)

// 发起新发送占位时滚到底部，确保立即看到发送中/失败反馈
watch(
  () => chat.outgoing.value.length,
  (nextLength, prevLength) => {
    if (nextLength > (prevLength ?? 0) && !chat.loading.value) {
      atBottom.value = true
      newIncomingCount.value = 0
      void scrollToBottom()
    }
  },
  { flush: 'post' },
)

// 监听消息内容高度变化（例如图片异步加载完成），底部贴底、历史区保持原锚点不跳动
watch(
  messageListRef,
  (node) => {
    listResizeObserver?.disconnect()
    if (!node || typeof ResizeObserver === 'undefined') return
    listResizeObserver = new ResizeObserver(() => {
      const el = scroller.value
      if (!el || chat.loading.value || chat.historyLoading.value) return
      if (atBottom.value) {
        el.scrollTop = el.scrollHeight
        if (documentVisible.value) void chat.markVisibleRead()
      } else if (savedAnchorId) {
        restoreAnchor(el, savedAnchorId, savedAnchorOffset)
      }
    })
    listResizeObserver.observe(node)
  },
  { flush: 'post' },
)

function visibilityChanged() {
  documentVisible.value = document.visibilityState === 'visible'
  if (documentVisible.value) {
    if (atBottom.value) {
      void scrollToBottom()
    } else {
      checkScroll()
    }
  }
}

function updateNarrowScreen(event: MediaQueryListEvent) {
  isNarrow.value = event.matches
  viewportHeight.value = window.visualViewport?.height ?? window.innerHeight
}

function updateViewportMetrics() {
  viewportHeight.value = window.visualViewport?.height ?? window.innerHeight
  if (atBottom.value && !chat.loading.value) {
    void scrollToBottom()
  }
}

onMounted(() => {
  document.addEventListener('visibilitychange', visibilityChanged)
  narrowQuery.addEventListener('change', updateNarrowScreen)
  window.addEventListener('resize', updateViewportMetrics)
  window.visualViewport?.addEventListener('resize', updateViewportMetrics)
})

onScopeDispose(() => {
  listResizeObserver?.disconnect()
  document.removeEventListener('visibilitychange', visibilityChanged)
  narrowQuery.removeEventListener('change', updateNarrowScreen)
  window.removeEventListener('resize', updateViewportMetrics)
  window.visualViewport?.removeEventListener('resize', updateViewportMetrics)
})
</script>

<template>
  <section class="chat-page" :class="{ 'is-keyboard-open': isKeyboardOpen }" :style="chatPageStyle">
    <header class="chat-header">
      <div class="chat-header-main">
        <RouterLink :to="teamRoutePath('conversations')" class="chat-back-link">
          ← 返回会话列表
        </RouterLink>
        <div class="chat-title-row">
          <h1 class="chat-title">{{ title }}</h1>
          <el-tag v-if="isTeamConversation" size="small" type="primary" effect="plain"
            >队伍群</el-tag
          >
          <el-tag v-else-if="chat.conversation.value" size="small" type="info" effect="plain">
            私聊
          </el-tag>
          <el-tag v-if="isReadOnly" size="small" type="info">只读</el-tag>
        </div>
        <p class="chat-subtitle">可见时每 4 秒同步新消息 · 消息时间为北京时间</p>
      </div>
      <div class="chat-header-actions">
        <el-button
          size="small"
          :loading="chat.loading.value"
          :disabled="sending"
          @click="reloadConversation"
          >重新加载</el-button
        >
      </div>
    </header>

    <div v-if="chat.loading.value" class="chat-state-panel panel" role="status">
      <p>正在加载会话与最新消息…</p>
    </div>

    <div v-else-if="chat.error.value" class="chat-state-panel panel" role="alert">
      <p class="form-error">{{ chat.error.value }}</p>
      <div class="chat-state-actions">
        <el-button type="primary" plain @click="reloadConversation">重试</el-button>
        <RouterLink to="/conversations" class="chat-fallback-link">查看有效会话</RouterLink>
      </div>
    </div>

    <template v-else>
      <div class="chat-banners">
        <div v-if="chat.pollError.value" role="alert" class="chat-banner is-error">
          <span>{{ chat.pollError.value }}</span>
          <el-button size="small" :loading="chat.polling.value" @click="chat.poll">
            重试同步
          </el-button>
        </div>
        <div v-if="chat.readError.value" role="alert" class="chat-banner is-warning">
          <span>已读位置更新失败：{{ chat.readError.value }}</span>
          <el-button size="small" :loading="chat.reading.value" @click="chat.markVisibleRead">
            重试已读
          </el-button>
        </div>
        <div v-if="chat.sendBlocked.value" role="alert" class="chat-banner is-error">
          <span>当前发送被拒绝，可能存在屏蔽关系或成员资格已变化；请核对后重新加载。</span>
          <el-button size="small" :disabled="sending" @click="reloadConversation">
            重新加载
          </el-button>
        </div>
        <div v-if="isReadOnly" role="status" class="chat-banner is-info">
          <span>此会话已只读，可查看历史消息，不能发送。</span>
        </div>
        <div v-if="showEntryUnreadBanner" role="status" class="chat-banner is-unread">
          <span>
            进入会话时有 {{ entryUnreadCount > 99 ? '99+' : entryUnreadCount }} 条未读消息
          </span>
          <button
            type="button"
            class="chat-banner-close"
            aria-label="关闭未读提示"
            @click="entryUnreadDismissed = true"
          >
            知道了
          </button>
        </div>
      </div>

      <div class="chat-viewport panel">
        <div
          ref="scroller"
          class="chat-messages"
          role="region"
          aria-label="聊天消息"
          tabindex="0"
          @scroll="checkScroll"
        >
          <div ref="messageListRef" class="chat-message-list">
            <div class="chat-history-bar">
              <el-button
                v-if="chat.historyPage.value > 1"
                size="small"
                :loading="chat.historyLoading.value"
                @click="older"
                >加载更早消息</el-button
              >
              <p v-else-if="chat.messages.value.length > 0" class="chat-history-end">
                已到历史消息起点
              </p>
              <div v-if="chat.historyError.value" role="alert" class="chat-history-error">
                <span class="form-error">{{ chat.historyError.value }}</span>
                <el-button size="small" :loading="chat.historyLoading.value" @click="older">
                  重试加载
                </el-button>
              </div>
            </div>

            <el-empty v-if="!hasContent" description="暂无消息，开始交流吧。" />

            <ChatMessageItem
              v-for="(item, index) in chat.messages.value"
              :key="item.id"
              :message="item"
              :is-mine="item.senderId === auth.user?.id"
              :show-date-divider="shouldShowDateDivider(index)"
              :date-label="getMessageDateKey(item.createdAt)"
            >
              <template #attachments="{ attachments, message }">
                <ChatMessageAttachments
                  :attachments="attachments"
                  :message-id="message.id"
                  :loader="attachmentLoaderView"
                  :scroll-root="scroller"
                  @preview="openAttachmentLightbox"
                />
              </template>
            </ChatMessageItem>

            <ChatOutgoingItem
              v-for="item in chat.outgoing.value"
              :key="item.input.clientMessageId"
              :item="item"
              :sender-display-name="currentUserName"
              :sending-locked="sending"
              :can-send="chat.canSend.value"
              :attachment-previews="getOutgoingPreviews(item)"
              @retry="chat.retry"
            />
          </div>
        </div>

        <div v-if="showJumpButton || !chat.caughtUp.value" class="chat-floating-bar">
          <span v-if="!chat.caughtUp.value" class="chat-sync-pill" role="status">
            正在补齐新消息…
          </span>
          <button
            v-if="showJumpButton"
            type="button"
            class="chat-jump-btn"
            :class="{ 'has-new': newIncomingCount > 0 }"
            @click="jumpToLatest"
          >
            <template v-if="newIncomingCount > 0">
              ↓ {{ newIncomingCount > 99 ? '99+' : newIncomingCount }} 条新消息
            </template>
            <template v-else>↓ 回到最新消息</template>
          </button>
        </div>
      </div>

      <ChatComposer
        v-model="content"
        :can-send="chat.canSend.value"
        :sending="sending"
        :read-only="isReadOnly"
        :send-blocked="chat.sendBlocked.value"
        :source-id="sourceId"
        :include-source="includeSource"
        :form-error="formError"
        :has-attachments="imageDraft.uploadedAttachmentIds.value.length > 0"
        :attachments-blocked="imageDraft.hasBlockingItems.value"
        :compact="isKeyboardOpen"
        @update:include-source="includeSource = $event"
        @submit="send"
      >
        <template v-if="showDraftBar" #attachments-draft>
          <ChatImageDraftBar
            :items="imageDraft.items.value"
            :total-bytes="imageDraft.totalBytes.value"
            :validation-notice="imageDraft.validationNotice.value"
            :locked="sending"
            :can-upload="chat.canSend.value"
            :compact="isKeyboardOpen"
            @remove="imageDraft.removeItem"
            @retry="imageDraft.retryItem($event)"
            @reupload="imageDraft.retryItem($event, { forceNewUploadId: true })"
            @replace="imageDraft.replaceFile"
            @clear="imageDraft.clear()"
            @dismiss-notice="imageDraft.dismissValidationNotice"
            @preview="openDraftLightbox"
          />
        </template>

        <template #toolbar>
          <input
            ref="imageFileInputRef"
            type="file"
            class="chat-image-file-input"
            :accept="IMAGE_FILE_ACCEPT"
            multiple
            aria-hidden="true"
            tabindex="-1"
            @change="onImagesSelected"
          />
          <button
            type="button"
            class="chat-image-pick-btn"
            :disabled="!canPickImages"
            data-testid="chat-image-pick-btn"
            @click="triggerImagePicker"
          >
            选择图片
            <template v-if="imageDraft.items.value.length > 0">
              ({{ imageDraft.items.value.length }}/{{ MAX_IMAGE_ATTACHMENTS }})
            </template>
          </button>
          <span class="chat-image-limit-hint">JPEG/PNG/WebP · ≤10MB</span>
        </template>
      </ChatComposer>
    </template>

    <ChatImageLightbox
      :open="lightboxOpen"
      :slides="lightboxSlides"
      :index="lightboxIndex"
      :loader="attachmentLoaderView"
      @close="closeLightbox"
      @update:index="lightboxIndex = $event"
    />
  </section>
</template>

<style scoped>
.chat-page {
  max-width: 980px;
  width: 100%;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: 12px;
  height: calc(100dvh - 176px);
  min-height: 520px;
  max-height: 840px;
  min-width: 0;
}
.chat-header {
  flex-shrink: 0;
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  min-width: 0;
}
.chat-header-main {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
  flex: 1;
}
.chat-back-link {
  font-size: 13px;
  width: fit-content;
}
.chat-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
}
.chat-title {
  font-size: 22px;
  margin: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 100%;
}
.chat-subtitle {
  font-size: 12px;
  color: #78849a;
}
.chat-header-actions {
  flex-shrink: 0;
}
.chat-state-panel {
  padding: 28px 24px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.chat-state-actions {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
}
.chat-fallback-link {
  font-size: 14px;
}
.chat-banners {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.chat-banners:empty {
  display: none;
}
.chat-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 9px 14px;
  border-radius: 10px;
  font-size: 13px;
  border: 1px solid transparent;
}
.chat-banner.is-error {
  background: #fff3f4;
  border-color: #f6cfd3;
  color: #a62534;
}
.chat-banner.is-warning {
  background: #fff9ec;
  border-color: #f2ddb0;
  color: #8a5a00;
}
.chat-banner.is-info {
  background: #f4f6fa;
  border-color: #e2e7f0;
  color: #4f5d78;
}
.chat-banner.is-unread {
  background: #eef4ff;
  border-color: #d4e3ff;
  color: #2651c7;
}
.chat-banner-close {
  border: 0;
  background: transparent;
  color: #2651c7;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  padding: 2px 6px;
  border-radius: 6px;
}
.chat-banner-close:hover {
  background: #dce8ff;
}
.chat-viewport {
  position: relative;
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: #fff;
}
.chat-messages {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overflow-x: hidden;
  padding: 16px 20px 24px;
  overflow-anchor: none;
  overscroll-behavior: contain;
  -webkit-overflow-scrolling: touch;
}
.chat-message-list {
  min-width: 0;
}
.chat-history-bar {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
}
.chat-history-end {
  font-size: 12px;
  color: #9ba5b6;
}
.chat-history-error {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  justify-content: center;
  font-size: 12px;
}
.chat-floating-bar {
  position: absolute;
  left: 50%;
  transform: translateX(-50%);
  bottom: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  z-index: 4;
  pointer-events: none;
  max-width: calc(100% - 24px);
}
.chat-sync-pill,
.chat-jump-btn {
  pointer-events: auto;
  border-radius: 999px;
  font-size: 12px;
  line-height: 1.2;
  padding: 7px 13px;
  box-shadow: 0 4px 14px rgba(32, 48, 75, 0.12);
}
.chat-sync-pill {
  background: rgba(255, 255, 255, 0.94);
  border: 1px solid #dce3ef;
  color: #4f5d78;
}
.chat-jump-btn {
  border: 1px solid #d5dff2;
  background: #fff;
  color: #2548a8;
  font-weight: 600;
  cursor: pointer;
  transition:
    background-color 0.15s ease,
    transform 0.15s ease;
}
.chat-jump-btn:hover {
  background: #f2f6ff;
  transform: translateY(-1px);
}
.chat-jump-btn.has-new {
  background: #386cf4;
  border-color: #386cf4;
  color: #fff;
}
.chat-jump-btn.has-new:hover {
  background: #234ec0;
}
.chat-image-file-input {
  display: none;
}
.chat-image-pick-btn {
  border: 1px solid #d5dff2;
  background: #f5f8ff;
  color: #2548a8;
  font-size: 12px;
  font-weight: 600;
  padding: 4px 10px;
  border-radius: 6px;
  cursor: pointer;
  white-space: nowrap;
}
.chat-image-pick-btn:hover:not(:disabled) {
  background: #e9f0ff;
  border-color: #b7cbf7;
}
.chat-image-pick-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
.chat-image-limit-hint {
  font-size: 11px;
  color: #9ba5b6;
  white-space: nowrap;
}
@media (max-width: 760px) {
  .chat-image-limit-hint {
    display: none;
  }
  .chat-page {
    height: calc(var(--chat-viewport-height, 100dvh) - 108px);
    min-height: 280px;
    max-height: none;
    gap: 8px;
  }
  .chat-page.is-keyboard-open {
    height: calc(var(--chat-viewport-height, 100dvh) - 96px);
    min-height: 240px;
    gap: 6px;
  }
  .chat-header {
    align-items: center;
    gap: 8px;
  }
  .chat-title {
    font-size: 18px;
  }
  .chat-page.is-keyboard-open .chat-header-main {
    flex-direction: row;
    align-items: center;
    gap: 8px;
  }
  .chat-page.is-keyboard-open .chat-back-link {
    font-size: 12px;
    white-space: nowrap;
  }
  .chat-page.is-keyboard-open .chat-title {
    font-size: 16px;
  }
  .chat-page.is-keyboard-open .chat-subtitle {
    display: none;
  }
  .chat-messages {
    padding: 12px 12px 20px;
  }
  .chat-floating-bar {
    bottom: 10px;
  }
}
</style>
