<script setup lang="ts">
import { computed, nextTick, onMounted, onScopeDispose, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useConversation } from '@/composables/useConversation'
import { teamRoutePath } from '@/router/team-routes'
import { createMessageDraft } from '@/utils/conversation-messages'
import { countMessagesAfter, getMessageDateKey, isNearBottom } from '@/utils/chat-scroll'
import ChatMessageItem from '@/components/conversation/ChatMessageItem.vue'
import ChatOutgoingItem from '@/components/conversation/ChatOutgoingItem.vue'
import ChatComposer from '@/components/conversation/ChatComposer.vue'
import type { SendMessageInput } from '@/types/conversation'

const route = useRoute(),
  auth = useAuthStore()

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
  if (!restoreAnchor(target, anchor.id, anchor.offset)) {
    target.scrollTop = prevScrollTop + (target.scrollHeight - prevScrollHeight)
  }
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
  try {
    const previous = submittedDraft.value
    const draft =
      previous?.content === content.value && previous.sourceRecruitmentId === composerSource.value
        ? previous
        : createMessageDraft(content.value, composerSource.value)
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
    if (content.value === draft.content && composerSource.value === draft.sourceRecruitmentId) {
      content.value = ''
    }
    submittedDraft.value = undefined
  },
)

// 切换会话或切换登录身份时重置页面本地状态
watch(
  () => [route.params.id, auth.token],
  () => {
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
            />

            <ChatOutgoingItem
              v-for="item in chat.outgoing.value"
              :key="item.input.clientMessageId"
              :item="item"
              :sender-display-name="currentUserName"
              :sending-locked="sending"
              :can-send="chat.canSend.value"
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
        :compact="isKeyboardOpen"
        @update:include-source="includeSource = $event"
        @submit="send"
      />
    </template>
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
@media (max-width: 760px) {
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
