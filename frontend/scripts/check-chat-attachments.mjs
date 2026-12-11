// 本地受控图片附件契约与 Vue effectScope 回归；不是实际后端联调。
await import('./check-auth.mjs')
import assert from 'node:assert/strict'
import { effectScope, nextTick, ref } from 'vue'

const { request } = await import('../src/api/request.ts')
const { useAuthStore } = await import('../src/stores/auth.ts')
const { useConversationsStore } = await import('../src/stores/conversations.ts')
const { useConversation } = await import('../src/composables/useConversation.ts')
const { useImageAttachmentsDraft } = await import('../src/composables/useImageAttachmentsDraft.ts')
const { useConversationAttachmentLoader } =
  await import('../src/composables/useConversationAttachmentLoader.ts')
const { createMessageDraft } = await import('../src/utils/conversation-messages.ts')
const {
  MAX_IMAGE_FILE_BYTES,
  MAX_TOTAL_IMAGE_BYTES,
  isValidAttachmentUuid,
  sameAttachmentIds,
  validateReplacementImage,
  validateSelectedImages,
} = await import('../src/utils/chat-attachments.ts')
const axios = (await import('axios')).default

globalThis.document = new EventTarget()
document.visibilityState = 'visible'

const activeObjectUrls = new Set()
let objectUrlSeq = 0
const originalCreateObjectURL = URL.createObjectURL
const originalRevokeObjectURL = URL.revokeObjectURL
URL.createObjectURL = () => {
  const url = `blob:contract-${++objectUrlSeq}`
  activeObjectUrls.add(url)
  return url
}
URL.revokeObjectURL = (url) => {
  activeObjectUrls.delete(url)
}

function makeFakeFile(name, type, sizeBytes) {
  const file = new File(['x'], name, { type })
  Object.defineProperty(file, 'size', { value: sizeBytes })
  return file
}

async function until(test, label = '等待异步状态超时') {
  for (let i = 0; i < 300; i++) {
    if (test()) return
    await new Promise((resolve) => setTimeout(resolve, 5))
  }
  throw new Error(label)
}

// 1. 纯校验工具测试
{
  const jpeg = makeFakeFile('a.jpg', 'image/jpeg', 1024)
  const png = makeFakeFile('b.png', 'image/png', 2048)
  const webp = makeFakeFile('c.webp', '', 4096)
  const svg = makeFakeFile('evil.svg', 'image/svg+xml', 512)
  const gif = makeFakeFile('anim.gif', 'image/gif', 512)
  const empty = makeFakeFile('empty.png', 'image/png', 0)
  const huge = makeFakeFile('huge.jpg', 'image/jpeg', MAX_IMAGE_FILE_BYTES + 1)

  const res = validateSelectedImages([jpeg, svg, gif, empty, huge, png, webp], 0, 0)
  assert.equal(res.accepted.length, 3, '仅接受 JPEG/PNG/WebP 且过滤不合法文件')
  assert.equal(res.rejected.length, 4)

  const tenFiles = Array.from({ length: 10 }, (_, idx) =>
    makeFakeFile(`img-${idx}.png`, 'image/png', 1024),
  )
  const countRes = validateSelectedImages(tenFiles, 0, 0)
  assert.equal(countRes.accepted.length, 9, '单条消息最多 9 张图片')
  assert.equal(countRes.rejected.length, 1)

  const fourLarge = Array.from({ length: 4 }, (_, idx) =>
    makeFakeFile(`big-${idx}.jpg`, 'image/jpeg', 8 * 1024 * 1024),
  )
  const totalRes = validateSelectedImages(fourLarge, 0, 0)
  assert.equal(totalRes.accepted.length, 3, '合计大小不能超过 30 MiB')
  assert.equal(totalRes.rejected.length, 1)

  assert.equal(
    validateReplacementImage(
      makeFakeFile('rep.png', 'image/png', 6 * 1024 * 1024),
      24 * 1024 * 1024,
    ),
    null,
    '替换文件时扣除旧文件大小后 30 MiB 边界应允许',
  )
  assert.ok(
    validateReplacementImage(
      makeFakeFile('rep.png', 'image/png', 6 * 1024 * 1024 + 1),
      24 * 1024 * 1024,
    ),
    '替换文件超 30 MiB 应拒绝',
  )
  assert.equal(MAX_TOTAL_IMAGE_BYTES, 30 * 1024 * 1024)
  assert.equal(sameAttachmentIds([1, 2], [1, 2]), true)
  assert.equal(sameAttachmentIds([1, 2], [2, 1]), false)
}

const auth = useAuthStore()
const conversations = useConversationsStore()
const originalAdapter = request.defaults.adapter
let unauthorizedEvents = 0
const onUnauthorized = () => {
  unauthorizedEvents++
  auth.clear()
}
window.addEventListener('teamflow:unauthorized', onUnauthorized)

auth.accept({ token: 'att-token-1', user: { id: 7, displayName: '测试员', skills: [] } })

let nextAttachmentId = 100
let activeUploads = 0
let peakUploads = 0
let activeLoads = 0
let peakLoads = 0
let uploadCalls = []
let contentCalls = []
let messageWrites = []
let conversationDenied = false
let uploadMode = 'normal'
let contentMode = 'normal'
let holdUploadRelease = null
let holdUploadArrived = null
let holdContentRelease = null
let holdContentArrived = null
let failOnceFileName = ''
let failOnceContentId = 0
let loseMessageReply = false
const uploadLedger = new Map()
const messages = []
const rows = [
  { id: 12, type: 'DIRECT', otherUserDisplayName: '私聊对象', status: 'ACTIVE', unreadCount: 0 },
  { id: 13, type: 'TEAM', recruitmentId: 5, status: 'ACTIVE', unreadCount: 0 },
]

function makeAxiosResponse(config, data, status = 200) {
  return { data, status, statusText: '', headers: {}, config }
}

function makeJsonResponse(config, data, status = 200, message = 'ok') {
  const code = status >= 200 && status < 300 ? 0 : status * 100
  return makeAxiosResponse(config, { code, message, data }, status)
}

function rejectAxios(config, status, message = 'contract error') {
  const res = makeJsonResponse(config, null, status, message)
  throw new axios.AxiosError(message, undefined, config, undefined, res)
}

request.defaults.adapter = async (config) => {
  const authHeader = config.headers?.Authorization ?? config.headers?.get?.('Authorization')
  if (contentMode === '401' && config.url?.includes('/conversation-attachments/')) {
    rejectAxios(config, 401, 'unauthorized')
  }
  assert.ok(
    typeof authHeader === 'string' && authHeader.startsWith('Bearer '),
    '所有附件与消息请求必须携带 Bearer Token',
  )

  if (config.url === '/conversations') {
    return makeJsonResponse(
      config,
      rows.filter((row) => !conversationDenied || row.id !== 12).map((row) => ({ ...row })),
    )
  }

  // 图片上传 POST /conversations/:id/attachments
  const uploadMatch = config.url?.match(/^\/conversations\/(\d+)\/attachments$/)
  if (uploadMatch && config.method === 'post') {
    const convId = Number(uploadMatch[1])
    assert.ok(config.data instanceof FormData, '上传请求体必须为 FormData')
    const file = config.data.get('file')
    const clientUploadId = String(config.data.get('clientUploadId') ?? '')
    assert.ok(isValidAttachmentUuid(clientUploadId), 'clientUploadId 必须符合标准 UUID 格式')

    uploadCalls.push({ convId, fileName: file.name, clientUploadId, authHeader })
    activeUploads++
    peakUploads = Math.max(peakUploads, activeUploads)
    try {
      if (holdUploadArrived) {
        holdUploadArrived({ convId, fileName: file.name, clientUploadId, signal: config.signal })
        await new Promise((resolve, reject) => {
          holdUploadRelease = resolve
          config.signal?.addEventListener(
            'abort',
            () => reject(new axios.CanceledError('aborted', undefined, config)),
            { once: true },
          )
        })
      } else {
        await new Promise((resolve) => setTimeout(resolve, 10))
      }
      if (config.signal?.aborted) {
        throw new axios.CanceledError('aborted', undefined, config)
      }
      if (uploadMode === '403-blocked') {
        rejectAxios(config, 403, 'private conversation is blocked')
      }
      if (uploadMode === '403-removed') {
        conversationDenied = true
        rejectAxios(config, 403, 'only active team members can access attachments')
      }
      if (uploadMode === '409-expired') {
        uploadMode = 'normal'
        rejectAxios(config, 409, 'clientUploadId is already used by another upload')
      }
      if (failOnceFileName && file.name === failOnceFileName) {
        failOnceFileName = ''
        throw new axios.AxiosError('network error', 'ECONNABORTED', config)
      }
      const key = `${convId}:${clientUploadId}`
      if (uploadLedger.has(key)) {
        return makeJsonResponse(config, uploadLedger.get(key), 200)
      }
      const record = {
        id: ++nextAttachmentId,
        conversationId: convId,
        uploaderId: 7,
        originalName: file.name,
        contentType: file.type || 'image/png',
        sizeBytes: file.size,
        width: 800,
        height: 600,
        status: 'UPLOADED',
        createdAt: '2026-12-05T10:00:00',
      }
      uploadLedger.set(key, record)
      return makeJsonResponse(config, record, 201)
    } finally {
      activeUploads--
    }
  }

  // 图片鉴权内容读取 GET /conversation-attachments/:id/content
  const contentMatch = config.url?.match(/^\/conversation-attachments\/(\d+)\/content$/)
  if (contentMatch && config.method === 'get') {
    const attachmentId = Number(contentMatch[1])
    assert.equal(config.responseType, 'blob', '图片内容读取必须设置 responseType=blob')
    contentCalls.push({ attachmentId, authHeader })
    activeLoads++
    peakLoads = Math.max(peakLoads, activeLoads)
    try {
      if (holdContentArrived) {
        holdContentArrived({ attachmentId, signal: config.signal })
        await new Promise((resolve, reject) => {
          holdContentRelease = resolve
          config.signal?.addEventListener(
            'abort',
            () => reject(new axios.CanceledError('aborted', undefined, config)),
            { once: true },
          )
        })
      } else {
        await new Promise((resolve) => setTimeout(resolve, 10))
      }
      if (config.signal?.aborted) {
        throw new axios.CanceledError('aborted', undefined, config)
      }
      if (contentMode === '403') {
        conversationDenied = true
        rejectAxios(config, 403, 'only active conversation members can access attachments')
      }
      if (failOnceContentId === attachmentId) {
        failOnceContentId = 0
        rejectAxios(config, 404, 'attachment not found')
      }
      const blob = new Blob([`image-${attachmentId}`], { type: 'image/png' })
      return makeAxiosResponse(config, blob, 200)
    } finally {
      activeLoads--
    }
  }

  // 会话消息读取与发送
  const convMatch = config.url?.match(/^\/conversations\/(\d+)\/messages$/)
  if (convMatch) {
    const convId = Number(convMatch[1])
    if (convId === 12 && conversationDenied) {
      rejectAxios(config, 403, 'only active conversation members can access messages')
    }
    if (config.method === 'post') {
      const body = JSON.parse(config.data)
      messageWrites.push(body)
      let saved = messages.find((m) => m.clientMessageId === body.clientMessageId)
      if (!saved) {
        const hasAttachments = Array.isArray(body.attachmentIds) && body.attachmentIds.length > 0
        saved = {
          id: messages.length + 1,
          conversationId: convId,
          senderId: 7,
          senderDisplayName: '测试员',
          clientMessageId: body.clientMessageId,
          sourceRecruitmentId: body.sourceRecruitmentId ?? null,
          content: hasAttachments && !body.content.trim() ? '[图片]' : body.content,
          messageType: !hasAttachments ? 'TEXT' : body.content.trim() ? 'MIXED' : 'IMAGE',
          attachments: hasAttachments
            ? body.attachmentIds.map((attId, sortOrder) => ({
                id: attId,
                originalName: `img-${attId}.png`,
                contentType: 'image/png',
                sizeBytes: 1234,
                width: 800,
                height: 600,
                contentUrl: `/api/conversation-attachments/${attId}/content`,
                sortOrder,
              }))
            : [],
          status: 'VISIBLE',
          createdAt: '2026-12-05T10:01:00',
        }
        messages.push(saved)
      }
      if (loseMessageReply) {
        loseMessageReply = false
        throw new axios.AxiosError('lost reply', 'ECONNABORTED', config)
      }
      return makeJsonResponse(config, saved, 201)
    }
    const filtered = messages.filter(
      (m) =>
        m.conversationId === convId &&
        (!config.params?.afterMessageId || m.id > config.params.afterMessageId),
    )
    return makeJsonResponse(config, {
      records: filtered,
      page: 1,
      pageSize: 50,
      total: filtered.length,
      hasMore: false,
      unreadCount: 0,
    })
  }

  throw new Error(`未处理的契约请求: ${config.method} ${config.url}`)
}

const scope = effectScope()
const convId = ref(12)
const visible = ref(false)
let chat
let draft
let loader

try {
  scope.run(() => {
    chat = useConversation(convId, visible)
    draft = useImageAttachmentsDraft(convId, {
      locked: chat.sending,
      maxConcurrency: 2,
      onUploadForbidden: () => chat.handleAttachmentUploadForbidden(),
    })
    loader = useConversationAttachmentLoader(convId, {
      maxConcurrency: 3,
      onForbidden: (cause) => {
        draft.clear(true)
        chat.handleAttachmentReadForbidden(cause)
      },
    })
  })

  await until(() => !chat.loading.value, '初始会话加载超时')

  // 2. 并发限制、单图失败隔离与同 UUID 重试
  failOnceFileName = 'second.png'
  const added = draft.addFiles([
    makeFakeFile('first.jpg', 'image/jpeg', 1000),
    makeFakeFile('second.png', 'image/png', 2000),
    makeFakeFile('third.webp', 'image/webp', 3000),
    makeFakeFile('fourth.png', 'image/png', 4000),
  ])
  assert.equal(added.addedCount, 4)
  assert.equal(draft.hasBlockingItems.value, true, '上传未全部完成前必须阻塞发送')
  await until(
    () => draft.items.value.every((i) => i.status === 'uploaded' || i.status === 'failed'),
    '等待批量上传完成超时',
  )
  assert.ok(peakUploads <= 2, `上传并发应受限于 2，实际峰值=${peakUploads}`)
  assert.equal(draft.items.value[0].status, 'uploaded')
  assert.equal(draft.items.value[1].status, 'failed', '单图失败不能影响其他草稿')
  assert.equal(draft.items.value[2].status, 'uploaded')
  assert.equal(draft.items.value[3].status, 'uploaded')
  assert.equal(draft.hasBlockingItems.value, true, '存在失败图片时仍须阻塞发送')

  // 单图失败重试必须复用原 UUID 且双击锁定
  const failedItem = draft.items.value[1]
  const originalUuid = failedItem.clientUploadId
  assert.equal(draft.retryItem(failedItem.localId), true)
  assert.equal(draft.retryItem(failedItem.localId), false, '重试进行中双击必须锁定')
  await until(() => draft.items.value[1].status === 'uploaded', '等待单图重试成功超时')
  const secondCalls = uploadCalls.filter((c) => c.fileName === 'second.png')
  assert.equal(secondCalls.length, 2)
  assert.equal(secondCalls[0].clientUploadId, originalUuid)
  assert.equal(secondCalls[1].clientUploadId, originalUuid, '失败重试必须复用原 clientUploadId')
  assert.equal(draft.hasBlockingItems.value, false)

  // 3. 409 过期/冲突重传生成新 UUID + 替换文件保持顺序并生成新 UUID + 移除释放 URL
  const urlsBeforeReplace = activeObjectUrls.size
  const replacedItem = draft.items.value[2]
  const oldReplaceUuid = replacedItem.clientUploadId
  uploadMode = '409-expired'
  const replaceResult = draft.replaceFile(
    replacedItem.localId,
    makeFakeFile('replaced.png', 'image/png', 2500),
  )
  assert.equal(replaceResult.ok, true)
  assert.notEqual(draft.items.value[2].clientUploadId, oldReplaceUuid, '替换文件必须生成新 UUID')
  assert.equal(activeObjectUrls.size, urlsBeforeReplace, '替换文件必须释放旧本地预览 URL')
  await until(() => draft.items.value[2].status === 'failed', '等待 409 冲突响应')
  assert.equal(draft.items.value[2].needsNewUploadId, true, '409 非只读冲突应标记需新 UUID')
  const conflictedUuid = draft.items.value[2].clientUploadId
  assert.equal(draft.retryItem(draft.items.value[2].localId), true)
  assert.notEqual(
    draft.items.value[2].clientUploadId,
    conflictedUuid,
    '过期/409 重新上传必须生成新 UUID',
  )
  await until(() => draft.items.value[2].status === 'uploaded', '等待重新上传成功')

  // 移除第 4 张草稿，验证释放 URL 且顺序保持 [0, 1, 2]
  const removedId = draft.items.value[3].localId
  const expectedOrder = [
    draft.items.value[0].attachmentId,
    draft.items.value[1].attachmentId,
    draft.items.value[2].attachmentId,
  ]
  assert.equal(draft.removeItem(removedId), true)
  assert.deepEqual(draft.uploadedAttachmentIds.value, expectedOrder, '附件 ID 必须严格按选图顺序')
  assert.equal(activeObjectUrls.size, 3)

  // 4. 发送纯图片消息，模拟发送失败 -> 保留草稿 -> 重试复用原 clientMessageId 与 attachmentIds -> 成功后清理
  loseMessageReply = true
  const pureImageDraft = createMessageDraft('', undefined, draft.uploadedAttachmentIds.value)
  assert.equal(pureImageDraft.content, '', '纯图片消息正文必须为空字符串')
  assert.deepEqual(pureImageDraft.attachmentIds, expectedOrder)
  await chat.send(pureImageDraft)
  assert.equal(chat.outgoing.value.length, 1)
  assert.equal(chat.outgoing.value[0].state, 'failed')
  assert.equal(draft.items.value.length, 3, '发送失败必须保留本地图片草稿')
  await chat.retry(chat.outgoing.value[0])
  await until(() => !chat.polling.value)
  assert.equal(chat.outgoing.value.length, 0)
  assert.deepEqual(messageWrites[0], messageWrites[1], '消息重试必须复用 clientMessageId 与附件 ID')
  const confirmedMsg = chat.messages.value.find(
    (m) => m.clientMessageId === pureImageDraft.clientMessageId,
  )
  assert.equal(confirmedMsg.messageType, 'IMAGE')
  assert.deepEqual(
    confirmedMsg.attachments.map((a) => a.id),
    expectedOrder,
  )
  draft.clear(true)
  assert.equal(activeObjectUrls.size, 0, '清理草稿后本地预览 URL 必须全部释放')

  // 5. 历史图片按需加载、限流并发、404 单图失败与单张重试、去重
  failOnceContentId = expectedOrder[1]
  for (const attId of [...expectedOrder, 201, 202, 203]) {
    loader.requestLoad(attId)
    loader.requestLoad(attId) // 重复请求应被去重
  }
  await until(
    () =>
      [...expectedOrder, 201, 202, 203].every((attId) => {
        const s = loader.getEntry(attId).status
        return s === 'loaded' || s === 'error'
      }),
    '等待历史图片加载完成超时',
  )
  assert.ok(peakLoads <= 3, `历史图片并发应受限于 3，实际峰值=${peakLoads}`)
  assert.equal(
    contentCalls.filter((c) => c.attachmentId === expectedOrder[0]).length,
    1,
    '同一附件 ID 不应重复请求',
  )
  assert.equal(loader.getEntry(expectedOrder[1]).status, 'error', '404 应只标记该图加载失败')
  assert.equal(chat.denied.value, false, '图片内容 404 不能退出聊天')
  assert.equal(loader.retryLoad(expectedOrder[1]), true)
  await until(() => loader.getEntry(expectedOrder[1]).status === 'loaded', '单张重试应成功')
  assert.equal(activeObjectUrls.size, 6)

  // 6. 切换会话隔离迟到上传与加载响应并释放全部 URL
  const uploadArrived = new Promise((resolve) => {
    holdUploadArrived = resolve
  })
  draft.addFiles([makeFakeFile('late-upload.png', 'image/png', 1024)])
  const lateUploadInfo = await uploadArrived
  const contentArrived = new Promise((resolve) => {
    holdContentArrived = resolve
  })
  loader.requestLoad(999)
  const lateContentInfo = await contentArrived

  convId.value = 13
  await nextTick()
  assert.equal(lateUploadInfo.signal.aborted, true, '切换会话必须中止进行中的上传请求')
  assert.equal(lateContentInfo.signal.aborted, true, '切换会话必须中止进行中的图片读取请求')
  assert.equal(draft.items.value.length, 0, '切换会话必须清空旧草稿')
  assert.equal(activeObjectUrls.size, 0, '切换会话必须释放全部 Blob 与预览 URL')
  holdUploadArrived = null
  holdContentArrived = null
  holdUploadRelease?.()
  holdContentRelease?.()
  await until(() => !chat.loading.value, '切换至会话 13 超时')

  // 7. 上传 403 私聊屏蔽 vs 图片读取 403 退出当前聊天
  convId.value = 12
  await nextTick()
  await until(() => !chat.loading.value, '切回会话 12 超时')
  uploadMode = '403-blocked'
  draft.addFiles([makeFakeFile('blocked.png', 'image/png', 1024)])
  await until(() => draft.items.value[0]?.status === 'failed', '等待上传 403 失败')
  await until(() => !chat.polling.value)
  assert.equal(chat.sendBlocked.value, true, '私聊屏蔽上传 403 应进入发送受限态')
  assert.equal(chat.denied.value, false, '私聊屏蔽但仍是成员时不应退出会话')
  uploadMode = 'normal'
  draft.clear(true)
  assert.equal(activeObjectUrls.size, 0)

  // 读取历史图片 403 -> 刷新会话列表并退出当前聊天，同时清空 Blob URL
  loader.requestLoad(expectedOrder[0])
  await until(() => loader.getEntry(expectedOrder[0]).status === 'loaded')
  assert.equal(activeObjectUrls.size, 1)
  contentMode = '403'
  loader.requestLoad(expectedOrder[1])
  await until(() => chat.denied.value === true, '图片内容 403 必须联动退出当前聊天')
  await until(() => !conversations.loading)
  assert.equal(activeObjectUrls.size, 0, '图片 403 退群时必须释放全部 Blob URL')
  assert.ok(!conversations.items.some((item) => item.id === 12), '失效会话应从会话列表中移除')

  // 8. 切换账号 / 401 登录失效释放 URL
  contentMode = 'normal'
  conversationDenied = false
  convId.value = 13
  await nextTick()
  await until(() => !chat.loading.value)
  loader.requestLoad(301)
  await until(() => loader.getEntry(301).status === 'loaded')
  assert.equal(activeObjectUrls.size, 1)
  contentMode = '401'
  loader.requestLoad(302)
  await until(() => unauthorizedEvents === 1, '图片 401 必须触发既有登录失效流程')
  assert.equal(auth.token, '')
  assert.equal(activeObjectUrls.size, 0, '登录失效后必须释放全部 Blob URL')

  console.log(
    'PASS: 图片校验、限流上传、同 UUID 幂等重试、409/替换新 UUID、发送交接与清理、鉴权 Blob 读取、404/403/401 处理及 URL 零泄漏',
  )
} finally {
  scope.stop()
  auth.clear()
  window.removeEventListener('teamflow:unauthorized', onUnauthorized)
  request.defaults.adapter = originalAdapter
  URL.createObjectURL = originalCreateObjectURL
  URL.revokeObjectURL = originalRevokeObjectURL
  assert.equal(activeObjectUrls.size, 0, '销毁后不能残留未释放的 Object URL')
}
