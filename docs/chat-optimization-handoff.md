# 聊天优化交接约定

本文件是本阶段聊天优化的唯一接口与验收依据。所有前后端实现以本文和当前主分支已有的会话、消息接口为准；本文未明确修改的行为继续沿用现有实现。

## 一、范围与原则

本阶段用两周完成聊天体验优化和图片消息基础能力，覆盖私聊和队伍群聊。

保留并不得破坏的现有能力：

- 会话列表、私聊唯一性和队伍群会话。
- 消息历史分页、`afterMessageId` 增量查询和前端短轮询。
- `clientMessageId` 幂等发送、未读数量、已读位置和现有错误码。
- 当前登录身份、会话成员状态、退出/移除后的权限撤销和私聊屏蔽规则。
- 现有纯文字消息请求、响应字段和数据库中的历史消息。

本阶段暂不实现普通文件附件、WebSocket/SSE、消息撤回、回复引用、表情、`@` 成员和聊天搜索。

## 二、兼容性边界

当前 `message.content` 是非空字段，并有禁止空白内容的数据库约束。为保持该约束和历史字段含义，新增 `messageType`（`TEXT` / `IMAGE` / `MIXED`）区分消息类型。纯图片请求允许前端发送空字符串，但后端保存兼容占位文本 `[图片]`，新客户端根据 `messageType=IMAGE` 隐藏该占位文本并展示附件；旧客户端忽略新字段时会显示 `[图片]`，不会遇到空内容或崩溃。带说明的图片消息保存原文字并使用 `MIXED`。

`TEXT` 消息仍要求 1–2000 个非空字符，既有文字请求和数据库非空 CHECK 不变。只有携带至少一个有效附件时才允许空白 `content`；服务端负责校验消息类型、正文和附件数量之间的一致性。

除新增附件字段外，现有请求路径、响应包装、文字字段和权限判断不改名、不删除、不改变含义。旧客户端发送纯文字消息时，行为必须与改动前一致。

## 三、图片上传接口

```http
POST /api/conversations/{conversationId}/attachments
Authorization: Bearer <token>
Content-Type: multipart/form-data
```

表单字段：

```text
file              必填，单个图片文件
clientUploadId    必填，前端生成的 UUID，长度不超过 64
```

约定：

- 仅支持 JPEG、PNG、WEBP；不接受 SVG，避免脚本和外部资源风险。
- 单张图片最大 10 MiB，像素总量最大 20 megapixels。
- 上传接口一次只接收一张图片；多图由前端分别上传，再在一条消息中关联多个附件。
- 后端根据文件内容和文件头校验真实类型，不能只相信请求中的 MIME 类型或文件名。
- 存储 key 由后端生成，不使用原始文件名作为路径，不向客户端暴露本地磁盘路径。
- 只有当前有效会话成员可以上传；权限复用现有会话访问规则。
- 同一会话、同一上传者重复使用 `clientUploadId` 时返回原上传记录，不创建重复附件；已过期的 key 不复活，客户端需为新上传生成新 UUID。
- 后端计算文件 SHA-256：同一幂等键且摘要相同则返回原记录；幂等键相同但文件内容不同则返回 `40900`。

成功响应的 `data`：

```json
{
  "id": 101,
  "conversationId": 12,
  "uploaderId": 7,
  "originalName": "设计稿.png",
  "contentType": "image/png",
  "sizeBytes": 245812,
  "width": 1280,
  "height": 720,
  "status": "UPLOADED",
  "createdAt": "2026-12-03T10:00:00"
}
```

错误沿用现有响应结构：未登录 `40100`，不是当前有效会话成员 `40300`，文件类型/大小/参数不合法 `40000`，会话不存在 `40400`，幂等键冲突或记录已过期 `40900`。

## 四、发送消息与附件关联

继续使用现有接口：

```http
POST /api/conversations/{conversationId}/messages
Authorization: Bearer <token>
Content-Type: application/json
```

请求在原字段基础上只新增可选字段 `attachmentIds`。纯图片请求允许 `content` 为空字符串：

```json
{
  "clientMessageId": "8c5c7b40-6a27-4a2f-9a51-2b80d4f0a8a1",
  "content": "",
  "sourceRecruitmentId": null,
  "attachmentIds": [101, 102]
}
```

带说明的图片消息将 `content` 设为说明文本；纯文字消息仍省略 `attachmentIds`。

约定：

- `clientMessageId` 仍由前端创建并持久保存；失败重试必须复用同一个值。
- `content` 字段继续必填且字符串长度不超过 2000；无附件时仍必须为 1–2000 个非空字符。带附件时允许空字符串或空白字符串，服务端存储 `[图片]` 作为兼容占位文本。`sourceRecruitmentId` 继续沿用现有公开招募来源规则。
- `attachmentIds` 可省略或为空数组，最多 9 个；图片总大小上限 30 MiB。
- 所有附件必须属于当前用户、当前会话，状态为 `UPLOADED`，且不能已经关联其他消息。
- 后端在一个事务中创建消息并写入消息附件关联；成功后附件状态变为 `ATTACHED`。
- 服务端推导并返回 `messageType`：无附件为 `TEXT`，有附件且正文为空白为 `IMAGE`，有附件且正文非空为 `MIXED`；客户端不能提交或伪造类型。
- 相同 `clientMessageId` 重试时，若正文、来源招募和附件集合完全一致，返回已有消息；若内容不一致，返回 `40900`。
- 纯文字请求不需要传 `attachmentIds`，旧客户端无需修改即可继续工作。

## 五、消息返回结构

现有 `MessageVO` 字段全部保留，新增 `messageType` 和 `attachments` 字段。历史消息 `messageType` 为 `TEXT`，`attachments` 返回空数组而不是 `null`：

```json
{
  "id": 501,
  "conversationId": 12,
  "senderId": 7,
  "senderDisplayName": "Alice",
  "clientMessageId": "8c5c7b40-6a27-4a2f-9a51-2b80d4f0a8a1",
  "sourceRecruitmentId": null,
  "content": "[图片]",
  "messageType": "IMAGE",
  "status": "VISIBLE",
  "createdAt": "2026-12-03T10:01:00",
  "attachments": [
    {
      "id": 101,
      "originalName": "设计稿.png",
      "contentType": "image/png",
      "sizeBytes": 245812,
      "width": 1280,
      "height": 720,
      "contentUrl": "/api/conversation-attachments/101/content"
    }
  ]
}
```

消息历史和增量查询中的每条消息都使用同一字段，前端不需要另发请求查询附件列表。

## 六、图片访问

```http
GET /api/conversation-attachments/{attachmentId}/content
Authorization: Bearer <token>
```

该接口返回图片二进制和正确的 `Content-Type`，不使用统一 JSON `Result` 包装。每次访问都重新校验当前用户是否仍有该会话的有效访问权限；退出、移除或会话权限失效后，历史图片也不能继续访问。响应设置 `X-Content-Type-Options: nosniff`、安全的 inline 文件名和私有缓存策略。前端通过带 Token 的请求获取 Blob 并生成预览地址，不把 Token 拼到图片 URL 中。

## 七、数据结构约定

新增两张附件表，并为 `message` 增加一个兼容迁移：

- 新增 `message_type VARCHAR(20) NOT NULL DEFAULT 'TEXT'`，历史记录自动保持 `TEXT`。
- 为 `message_type` 增加 `TEXT` / `IMAGE` / `MIXED` 检查约束。
- 保留 `message.content` 类型、非空约束和原有禁止空白 CHECK；纯图片消息通过 `[图片]` 占位文本满足既有约束。
- 不修改或删除 `conversation`、`conversation_member` 的已有字段和约束；不重写历史消息。

### `conversation_attachment`

```text
id
conversation_id
uploader_id
client_upload_id
original_name
storage_key
content_type
sha256
size_bytes
width
height
status              UPLOADED / ATTACHED / EXPIRED
created_at
attached_at
```

`(conversation_id, uploader_id, client_upload_id)` 唯一，并提供 `(conversation_id, id)` 唯一键供下表复合外键引用。附件外键关联会话和上传者，状态、摘要和大小由服务端控制。

### `message_attachment`

```text
conversation_id
message_id
attachment_id
sort_order
created_at
```

以 `(conversation_id, message_id, sort_order)` 为主键或唯一键，`attachment_id` 全局唯一；通过 `(conversation_id, message_id)` 和 `(conversation_id, attachment_id)` 复合外键确保消息与附件属于同一会话。`message` 已有 `(conversation_id, id)` 唯一键，可供消息外键引用。

开发和测试环境可使用仓库外的本地私有目录；生产配置必须使用私有 MinIO/S3 兼容对象存储。统一通过存储接口读写，存储 key 和业务接口不得绑定具体磁盘路径；对象桶不得公开访问。未关联消息的 `UPLOADED` 附件在 24 小时后由清理任务标记为 `EXPIRED` 并删除对象，本阶段不开放用户删除附件接口。

## 八、前端交互约定

- 图片选择后先展示本地缩略图，再上传；上传完成后才允许发送图片消息。
- 上传和发送分别显示状态；失败时保留草稿并允许重试。
- 多张图片上传逐张或限量并发，任何失败都不能伪造消息发送成功。
- 图片预览按消息中的 `sort_order` 展示；历史图片使用带 Bearer Token 的内容接口按需加载，限制并发并在离开会话时释放 Blob URL。
- 图片消息支持点击预览，加载失败显示可重试提示。
- 继续使用现有历史分页、`afterMessageId` 轮询、已读推进和消息合并去重逻辑。
- 发送按钮和上传按钮在进行中锁定，避免重复提交；重试复用原 `clientUploadId` 和 `clientMessageId`。
- 私聊和队伍群聊使用同一套消息附件类型和展示组件。
- 成员被退出、移除、屏蔽或会话失效时，按现有 `401/403/404` 处理并刷新会话列表。

## 九、两周交付范围

### 第一周：最小闭环

- 后端完成附件表、migration、测试 schema、上传接口、图片访问接口和消息附件关联。
- 前端完成聊天气泡基础优化、图片选择、上传、预览和图片消息展示。
- 私聊和队伍群聊均能发送纯图片及带说明的图片消息。
- 刷新后能加载历史图片，文字消息、分页、轮询、未读、已读和权限逻辑不回归。

### 第二周：体验与稳定性

- 完善多图展示、图片放大、上传/发送失败重试、未读分隔线、新消息提示和滚动行为。
- 完善移动端、长消息、图片加载失败和快速重复操作。
- 补齐并发、成员撤权、跨会话、非法文件、重复上传和重复发送测试。
- 更新 API、migration、测试 schema、前端类型和交接说明。

本阶段明确不加入普通文件、WebSocket/SSE、撤回、回复、表情、`@` 或搜索；如需增加，必须单独调整范围和验收时间。

## 十、分工

### 前端整体

由前端负责人统一安排三位前端协作：聊天视觉和布局、图片选择/上传/预览、发送状态和异常处理、移动端适配，以及现有分页/轮询/未读/已读回归。

### 后端一：附件基础

负责附件表和迁移、文件存储抽象、上传与访问接口、文件校验、SHA-256 上传幂等、临时附件清理和对应测试。开发环境使用仓库外私有目录，生产配置接入私有 S3 兼容存储。

### 后端二：消息关联

负责 `message_type` 增量迁移、`attachmentIds` 请求扩展、消息类型推导和兼容占位文本、消息返回附件和稳定顺序、事务关联、消息幂等一致性、会话权限复用和对应测试。

两位后端必须共同遵守本文的字段、状态、错误码和权限约定；任何契约变更先更新本文并通知前端，不在各自分支私自改字段。

## 十一、验收清单

- 私聊和队伍群聊都能发送纯图片消息及带说明的图片消息。
- 图片上传失败、消息发送失败可以重试，重试不生成重复附件或重复消息。
- 图片刷新后仍可加载，图片类型和大小限制有效。
- 历史分页、增量轮询、未读数、已读位置和消息幂等保持正常。
- 非会话成员、退出成员和被移除成员不能上传、访问或发送消息。
- 现有屏蔽和队伍群成员权限不回归。
- 桌面端和移动端布局正常，长消息和图片加载失败有明确状态。
- 后端测试、前端检查、migration 和接口文档均已更新。

## 十二、协作方式

本文放在仓库根目录 `docs/`，作为唯一正式版本，随代码分支提交。负责人在群里发送本文链接、当前分支名和关键限制；群消息只用于通知，不复制另一份完整契约。实现中发现需要改变现有基础行为时，先在文档中提出变更并经过负责人确认，再修改代码。
