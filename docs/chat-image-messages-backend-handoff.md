# 图片消息后端交接

12 月 12 日更新见[聊天图片消息稳定性后端交接](chat-image-message-hardening-handoff.md)，包含群聊重试修复、并发回滚测试和隔离迁移验证。

2026 年 12 月 6 日。基于 `main` 的 `77dc74b`，交付分支为 `feat/backend/chat-image-messages`。字段与限制沿用仓库的[聊天优化交接约定](chat-optimization-handoff.md)。

## 已完成

- 私聊和队伍群聊共用图片消息流程。上传接口返回附件 ID，发送接口按请求顺序关联附件，历史分页和 `afterMessageId` 增量查询返回相同的消息结构。
- 消息写入、附件状态从 `UPLOADED` 改为 `ATTACHED`、记录 `attached_at` 和写入 `message_attachment.sort_order` 同事务提交。绑定失败时该次发送的写入全部回滚。发送与清理竞争时，状态条件更新决定附件能否绑定。
- 先校验当前会话权限，再处理发送或重试。队伍成员退出或被移除后返回 `40300`，私聊继续检查双向屏蔽。

## 接口与重试

先调用 `POST /api/conversations/{conversationId}/attachments` 逐张上传，再用以下字段调用 `POST /api/conversations/{conversationId}/messages`。纯文字请求可以省略 `attachmentIds`。

```json
{
  "clientMessageId": "af591fec-2d41-454b-a30b-bf40b4703ecc",
  "content": "",
  "attachmentIds": [102, 101]
}
```

| 请求 | `messageType` | 返回的 `content` |
| --- | --- | --- |
| 有文字，无附件 | `TEXT` | 原文字 |
| 空白正文，有附件 | `IMAGE` | `[图片]` |
| 有文字，有附件 | `MIXED` | 原文字 |

`content` 必须提供字符串，最长 2000 字符。附件 ID 最多 9 个，必须为不同的正整数，合计不超过 30 MiB。附件须为当前用户在当前会话中上传且仍可绑定。参数不合法、附件不存在或归属不符返回 `40000`。附件已绑定、已过期或幂等请求内容冲突返回 `40900`。

发送成功沿用 HTTP 201。重试时复用原 `clientMessageId`、正文、`sourceRecruitmentId` 和同顺序的附件 ID，服务端返回原消息 ID。纯图片请求的空白正文统一保存为 `[图片]`，重试时可用空字符串。换序也会触发幂等冲突。

所有消息响应均保留原字段。历史文字消息为 `TEXT`，附件为空数组。每个图片对象提供 `id`、`originalName`、`contentType`、`sizeBytes`、`width`、`height` 和 `contentUrl`。前端沿用短轮询，按数组顺序展示图片，并携带 Bearer Token 请求 `contentUrl`。

## 数据库升级

已有开发库先选中目标数据库。若尚未安装 12 月 4 日附件迁移，先执行该脚本，再执行本周迁移。升级脚本可重复运行，历史消息默认 `TEXT`，原正文约束仍生效。新建开发库使用全量初始化脚本。[附件迁移](../database/migrations/20261204-conversation-attachments.sql) · [消息类型迁移](../database/migrations/20261206-message-type.sql) · [后端启动说明](../backend/README.md)

```sql
USE teamflow_recruitment;
SOURCE database/migrations/20261206-message-type.sql;
SOURCE database/migrations/20261211-attachment-object-cleanup.sql;
```

## 验证结果

Java 17 下 Maven `clean verify` 通过，45 项后端测试全部成功并完成打包。除消息关联覆盖外，附件加固测试覆盖 JPEG/PNG/WEBP 内容识别、伪造 MIME、损坏文件、大小与像素上限、上传幂等、成员撤权、本地路径校验、数据库失败回滚和过期对象清理重试。H2 schema 另行验证了历史写入默认 `TEXT`、新类型约束与原正文字段约束。

隔离的 MySQL 8.0.18 实例上，增量迁移和全量初始化均分别执行两次。增量升级保留历史消息字段和中文正文，默认值、类型和正文约束均通过验证。SQL 验证同时覆盖附件排序、唯一绑定、跨会话外键和事务回滚。

## 前端联调

- 分别在私聊和队伍群发送纯图片和图文消息，刷新后验证历史图片与轮询新增图片。界面按 `messageType` 展示，`IMAGE` 隐藏兼容占位文本。
- 模拟发送超时后用原消息键和原图片顺序重试，以消息 ID 去重。验证退出、被移除和私聊屏蔽后的错误提示。
