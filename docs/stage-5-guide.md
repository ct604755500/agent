# 第五阶段　确认并提交催办

用户输入「帮我催办 C1001，希望售后反馈处理进展」。助手调用 `prepare_complaint_reminder` 给出目标和草稿正文。业务服务读取 PostgreSQL 工单数据，核对工单归属和状态。已受理、处理中的工单可以催办，已处理、已关闭的工单会被拒绝。

## 从聊天到业务提交

1. 页面调用 `/messages/stream`。服务把本轮输入构造成 `UserMessage`，再交给 HarnessAgent。催办工具通过 SDK 注入的 `AgentState` 核对单号是否来自用户原话。
2. 模型提供 `complaint_id` 和 `content`。工具调用 `ComplaintService` 检查准备条件，将通过校验的内容留在本轮。Agent 完成后，应用保存草稿，页面从 `name` 为 `TURN_COMPLETED` 的 `CUSTOM` 事件的 `value.cards` 读取 `reminder` 卡片。用 `/messages` 联调时，对应字段是 JSON 的 `data.reminder`。
3. 用户按页面展示的内容确认或取消。页面提交 `POST /api/v1/complaint-assistant/sessions/{sessionId}/reminders/{draftId}/decision`，请求体只包含 `decision`。传 `CONFIRM` 提交，传 `CANCEL` 取消。
4. `ComplaintService` 按用户、会话和草稿定位记录。在同一个 PostgreSQL 事务内判断草稿决定。确认时重新检查工单归属和状态，并保存催办编号。接口直接返回结果，页面据此显示编号。取消后这份草稿结束，用户重新发起催办时可以生成新草稿。

确认接口沿用联调用户标识 `X-User-Id`。本阶段的业务数据保存在 `complaint_ticket_snapshot` 和 `complaint_reminder`。已提交的催办单是项目数据库中的业务记录，后续处理由业务系统接续。

## 重试与拒绝

| 场景 | 接口行为 |
| --- | --- |
| 首次确认有效草稿 | HTTP 200，`data.status` 为 `SUBMITTED`，返回 `reminderId` |
| 超时后重试确认，或两个实例同时确认 | 两次针对同一草稿的确认共用一个催办编号 |
| 工单在审阅期间已处理、关闭 | HTTP 409，草稿尚未提交 |
| 用户取消草稿 | HTTP 200，`data.status` 为 `CANCELLED` |
| 对已取消草稿再确认 | HTTP 409 |
| 草稿不存在、属于其他用户或会话 | HTTP 404 |

确认操作通过草稿所在行的事务控制幂等，每次重试使用原来的 `draftId` 和决定。同一个应用实例或另一个实例均可处理。Redis 继续承载会话状态和共享工作区，催办决定以 PostgreSQL 为准。

应用启动时 Flyway 会创建新表。可使用已导入开发数据中的 `customer-1` 和 `C1001`，从网页或 [requests.http](../requests.http) 验证流程。
