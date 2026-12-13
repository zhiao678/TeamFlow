# 图片上传与预览交接

## 当前实现

私聊和队伍群聊已接入上传、消息关联和鉴权读取。上传后的本地缩略图用于草稿预览，附件和消息关联后可通过内容接口读取。已有开发库按顺序应用缺少的迁移。[附件迁移](../../database/migrations/20261204-conversation-attachments.sql) · [消息类型迁移](../../database/migrations/20261206-message-type.sql) · [后端交接](../../docs/chat-image-messages-backend-handoff.md)

本模块负责图片草稿和附件预览组件。聊天页面负责人负责放置组件和处理滚动；发送层负责消息快照、请求和失败重试。见 [聊天界面与滚动交接](chat-ui-scroll-handoff.md)。

## 图片草稿与上传

- 选择后生成本地缩略图。支持 JPEG、PNG、WebP。前端提示单张最大 10 MiB、每条最多 9 张且合计最多 30 MiB。服务端最终校验实际文件类型、尺寸及不超过 2000 万像素的限制。
- 通过现有 Axios 携带登录 Token，向 `POST /api/conversations/{conversationId}/attachments` 提交 `multipart/form-data`，字段为 `file` 和 `clientUploadId`。每个请求只传一张，按逐张或有限并发上传。
- 每个草稿项记录文件、缩略图、`clientUploadId`、上传状态、错误和成功返回的附件 ID。单张失败只重试该文件并复用原 UUID；替换文件或确认原附件已过期时重新上传并生成新 UUID。双击时锁定对应操作。
- 按选图顺序收集已上传的附件 ID。任何所选图片仍在上传或失败时暂停图片消息提交。可移除未发送的本地草稿项，移除时释放本地 URL，服务端临时附件按现有过期机制清理。
- 切换会话、切换账号或销毁组件时取消请求并释放本地 URL。迟到的上传响应不能更新当前草稿。

## 现有消息发送入口

- 全部上传完成后把有序附件 ID 交给发送层，由 `createMessageDraft(content, sourceRecruitmentId, attachmentIds)` 建立一次快照，再调用 `chat.send(draft)`。纯图片使用空字符串正文，纯文字沿用现有请求。
- 上传失败重试沿用 `clientUploadId`。消息发送失败保留原文字和图片，重试复用原 `clientMessageId` 和附件 ID；发送回执或轮询确认后再清理草稿。
- 服务端返回 `messageType` 和按发送顺序排列的 `attachments`。当前响应可直接按数组顺序展示。相同消息编号重试时，正文、来源招募、附件 ID 和顺序都要保持一致，换序会引发 `40900`。[发送快照](../src/utils/conversation-messages.ts) · [消息类型](../src/types/conversation.ts)

## 历史图片与预览

- 用 Axios 对 `GET /api/conversation-attachments/{attachmentId}/content` 发起带 Bearer Token 的请求，设置 `responseType: 'blob'`。用 Blob URL 展示缩略图及点击放大，Token 保留在请求头。
- 按需读取并限制并发，以附件 ID 管理加载、加载失败和单张重试。离开会话、切换账号或销毁组件时，取消请求并释放已生成的 Blob URL。
- 图片内容接口返回 `403` 时，与聊天状态层联动刷新会话列表并退出当前聊天。上传 `403` 还可能是私聊屏蔽，先按现有发送受限逻辑处理并核对会话访问权限。图片内容 `404` 在该图片处显示加载失败；`401` 走现有登录处理。

## 验收

- 用真实上传接口验证三种文件格式、大小限制、同 UUID 重试、快速重复操作及一次上传失败不影响其他草稿。
- 私聊和队伍群已验证纯图、图文、多图顺序、刷新后的历史附件及增量轮询附件。私聊已验证失败重试沿用原请求体。[验收记录](chat-acceptance.md)
- 验证图片放大、加载失败和重试、不同会话间的隔离以及退出或移除后读取图片返回 `403`。离开会话后检查请求和 Blob URL 已清理。
- 运行 `npm run build`、`npm run lint:check`、`npm run format:check`、`node scripts/check-chat.mjs` 和 `node scripts/check-chat-attachments.mjs`。
