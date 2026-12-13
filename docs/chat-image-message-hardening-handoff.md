# 聊天图片消息稳定性 · 后端交接

2026 年 12 月 12 日。本周从 `feat/backend/chat-image-hardening-week2` 的 `bfd35cb` 创建 `feat/backend/chat-image-message-hardening`。接口沿用[聊天优化交接约定](chat-optimization-handoff.md)，请求示例见[图片消息后端交接](chat-image-messages-backend-handoff.md)。

## 本周修复

群聊里，已发送的消息用相同 `clientMessageId` 重试，如果把 `sourceRecruitmentId` 换成不存在的招募，原实现会在加锁阶段提前返回 `40400`。新增的接口测试复现了这一问题。现在仍按招募 ID 顺序加锁，先检查队伍、成员和会话权限，再比对已有消息。只有新消息才需要检查可选来源是否存在且可用。

| 联调操作 | 预期结果 |
| --- | --- |
| 用相同消息键、正文、来源和附件顺序重试 | HTTP 201，返回原消息 ID，未读数不重复增加 |
| 同键修改正文、来源或附件顺序 | HTTP 409，`40900`，包括把来源换成不存在的 ID |
| 新键指定不存在的招募来源 | HTTP 404，`40400` |
| 新键复用已绑定或已过期附件 | HTTP 409，`40900` |
| 使用不存在、其他用户或其他会话的附件 | HTTP 400，`40000` |
| 队伍或会话成员退出、被移除，或私聊双方存在屏蔽关系 | 发送返回 HTTP 403，`40300`。私聊屏蔽后仍可读取已有图片 |

## 回归验收

2026 年 12 月 12 日在 JDK 17.0.8、Maven 3.10.0 下执行 `clean verify`，57 项测试全部通过（基线 50 项，新增 7 项），无失败、错误或跳过，后端 JAR 打包成功。隔离 MySQL 8.0.18 验证脚本通过。接口使用 MockMvc 测试，本次未做浏览器端手工验收。

- 私聊和群聊均覆盖纯图片、图文和多图。以相反的上传顺序发送两张图，发送响应、历史分页和 `afterMessageId` 轮询均按请求顺序返回。旧客户端可省略 `attachmentIds`，历史文字仍返回 `TEXT` 和 `attachments: []`。旧的已读位置不会覆盖新的位置。
- 在 H2 中用两个连接等待真实行锁。清理先提交时，发送冲突且不留消息或关联。发送先提交时，清理保留附件和文件。相同消息键并发重试只产生一条消息和一组关联。
- 分别让消息插入和第二条附件关联触发数据库约束失败。确认消息和关联均回滚，两个附件仍是 `UPLOADED` 且 `attached_at` 为空，随后原请求可成功重试。

## 数据库与复验

本周没有新增生产迁移。已有开发库按顺序补齐缺失的[附件表](../database/migrations/20261204-conversation-attachments.sql)、[消息类型](../database/migrations/20261206-message-type.sql)、[清理标记](../database/migrations/20261211-attachment-object-cleanup.sql)。全量初始化脚本会重建表，切勿在需要保留数据的库上运行。

[隔离验证脚本](../database/tests/verify-chat-attachment-migrations.ps1) 在 Windows 上使用临时数据目录、唯一共享内存名和独立库 `chat_upgrade`，关闭 TCP 和 MySQL X。脚本先执行两次全量初始化，再还原到没有附件表和 `message_type` 的结构，插入中文历史消息后按顺序执行两轮迁移。每轮都比较三张表的定义，另验历史内容、清理标记、类型与排序约束、跨会话外键、唯一绑定和事务回滚。

H2 测试表补齐了三张表的 `created_at NOT NULL` 和附件清理索引。H2 用 `TIMESTAMP`、有符号整型和范围检查模拟 MySQL 的时间及无符号字段。并发场景在 H2 验证，MySQL 验证覆盖迁移和 SQL 约束。

在仓库根目录用 PowerShell 7 执行以下命令，后端使用 JDK 17。MySQL 安装目录不同时可传入 `-MySqlBase`。

```powershell
Push-Location backend
try { .\mvnw.cmd clean verify } finally { Pop-Location }
.\database\tests\verify-chat-attachment-migrations.ps1
```

## 后续联调

前端可用两个账号在私聊和队伍群分别上传两张图，调换顺序发送后刷新，对照另一端的轮询结果。模拟超时重发时保留原键和图片顺序，按消息 ID 去重。若用户改了说明或顺序，应先核实原消息是否已送达，避免把已绑定的附件当作新上传再次发送。
