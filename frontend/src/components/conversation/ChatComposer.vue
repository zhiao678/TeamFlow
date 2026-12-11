<script setup lang="ts">
import { computed } from 'vue'

const props = withDefaults(
  defineProps<{
    modelValue: string
    canSend: boolean
    sending: boolean
    readOnly: boolean
    sendBlocked: boolean
    sourceId?: number
    includeSource: boolean
    formError: string
    hasAttachments?: boolean
    attachmentsBlocked?: boolean
    compact?: boolean
  }>(),
  {
    hasAttachments: false,
    attachmentsBlocked: false,
    compact: false,
  },
)

const emit = defineEmits<{
  'update:modelValue': [value: string]
  'update:includeSource': [value: boolean]
  submit: []
}>()

const placeholder = computed(() => {
  if (props.readOnly) return '此会话已只读，可查看历史消息，不能发送。'
  if (props.sendBlocked) return '当前发送被拒绝，请核对屏蔽或成员状态后重新加载。'
  return '输入消息，按 Ctrl + Enter 或点击发送。失败消息可沿用原编号重试。'
})

const submitDisabled = computed(
  () =>
    !props.canSend ||
    props.sending ||
    props.attachmentsBlocked ||
    (!props.modelValue.trim() && !props.hasAttachments),
)

function onInput(event: Event) {
  emit('update:modelValue', (event.target as HTMLTextAreaElement).value)
}

function onSourceChange(event: Event) {
  emit('update:includeSource', (event.target as HTMLInputElement).checked)
}

function onKeydown(event: KeyboardEvent) {
  if ((event.ctrlKey || event.metaKey) && event.key === 'Enter' && !submitDisabled.value) {
    event.preventDefault()
    emit('submit')
  }
}
</script>

<template>
  <form
    class="chat-composer panel"
    :class="{ 'is-compact': compact }"
    @submit.prevent="emit('submit')"
  >
    <!-- 图片草稿区插槽：图片上传模块就绪后可直接挂载缩略图与上传状态 -->
    <div v-if="$slots['attachments-draft']" class="composer-attachments-draft">
      <slot name="attachments-draft" />
    </div>

    <div class="composer-input-wrap">
      <label for="message-content" class="composer-label">发送文本消息</label>
      <textarea
        id="message-content"
        :value="modelValue"
        :rows="compact ? 1 : 3"
        maxlength="2000"
        :disabled="!canSend || sending"
        :placeholder="placeholder"
        @input="onInput"
        @keydown="onKeydown"
      ></textarea>
    </div>

    <label v-if="sourceId" class="source-choice">
      <input
        :checked="includeSource"
        type="checkbox"
        :disabled="!canSend || sending"
        @change="onSourceChange"
      />
      <span>附带来源招募 #{{ sourceId }}</span>
    </label>

    <div class="composer-footer">
      <div class="composer-tools">
        <!-- 工具栏插槽：图片模块可在此放置选图按钮 -->
        <slot name="toolbar" />
        <span class="composer-count" :class="{ 'is-near-limit': modelValue.length >= 1800 }">
          {{ modelValue.length }} / 2000
        </span>
        <span class="composer-shortcut">Ctrl + Enter 发送</span>
      </div>
      <el-button
        native-type="submit"
        type="primary"
        :loading="sending"
        :disabled="submitDisabled"
        class="composer-submit"
        >发送</el-button
      >
    </div>

    <p v-if="formError" role="alert" class="form-error composer-error">{{ formError }}</p>
  </form>
</template>

<style scoped>
.chat-composer {
  flex-shrink: 0;
  padding: 12px 16px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  background: #fff;
}
.chat-composer.is-compact {
  padding: 6px 10px;
  gap: 6px;
}
.chat-composer.is-compact textarea {
  min-height: 38px;
  padding: 6px 10px;
}
.composer-attachments-draft {
  padding-bottom: 6px;
  border-bottom: 1px solid #edf0f6;
}
.composer-input-wrap {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.composer-label {
  font-size: 12px;
  font-weight: 500;
  color: #65718a;
}
.chat-composer.is-compact .composer-label {
  display: none;
}
.chat-composer textarea {
  width: 100%;
  min-height: 44px;
  max-height: 160px;
  resize: vertical;
  padding: 10px 12px;
  font: inherit;
  font-size: 14px;
  line-height: 1.5;
  color: #20304b;
  background: #fbfcfe;
  border: 1px solid #dce3ef;
  border-radius: 8px;
}
.chat-composer textarea:focus {
  outline: none;
  border-color: #386cf4;
  background: #fff;
}
.chat-composer textarea:disabled {
  background: #f5f7fb;
  color: #8b95a7;
  cursor: not-allowed;
}
.source-choice {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: #4f5d78;
  width: fit-content;
}
.composer-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.composer-tools {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12px;
  color: #78849a;
  min-width: 0;
}
.composer-count.is-near-limit {
  color: #bf303f;
  font-weight: 600;
}
.composer-shortcut {
  color: #9ba5b6;
}
.composer-submit {
  min-width: 80px;
}
.composer-error {
  font-size: 12px;
}
@media (max-width: 760px) {
  .chat-composer {
    padding: 10px 12px calc(10px + env(safe-area-inset-bottom, 0px));
  }
  .chat-composer textarea {
    font-size: 16px;
    padding: 8px 10px;
    resize: none;
  }
  .composer-shortcut {
    display: none;
  }
  .composer-submit {
    min-width: 76px;
    min-height: 36px;
  }
}
</style>
