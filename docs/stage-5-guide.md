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

## 跟进评估如何决定下一步

用自己的投诉单试一句「C1001 这单应该怎么跟进，有没有什么处理依据？」。页面的「评估投诉跟进」来自 AgentScope 的工具事件。后端处理顺序如下。

1. 模型选择 `assess_complaint_follow_up`，把候选工单号作为工具参数。AgentScope 注入本轮身份上下文和会话状态，工具核对单号来自用户原话。信息不够时先追问。
2. `ComplaintService.assessFollowUp` 查本人名下的工单，再按用户和工单号查最近一份待确认或已提交的催办记录。两次查询共享同一个数据库快照。
3. `ComplaintOntology` 用 Apache Jena 加载 `ontology/complaint.ttl`，在应用启动时推导状态所属的类别。比如 `PROCESSING` 对应 `ProcessingComplaint`，它属于 `ActiveComplaint`，同时也属于 `ComplaintTicket`。陌生编码保留为未知状态。
4. 服务结合工单阶段、催办资格和已有记录返回候选操作。比如已有草稿就提示回到原会话，有本地催办记录就提示核对记录。关单后可以按需查处理规范。
5. HarnessAgent 根据工具结果决定直接回答、查询 WeKnora 还是请用户澄清。用户明确要求催办时才准备草稿，页面确认时由 Java 服务重新校验工单归属和状态。

| 方法 | 在项目里的用法 |
| --- | --- |
| 任务分解 | 提示词和 `complaint-follow-up` Skill 把问题拆成定位工单、读取事实、评估操作和给出答复。用户能看到简明的业务依据和下一步。 |
| ReAct | HarnessAgent 执行模型选中的工具，再把实际结果交给模型判断下一步。例如先查到已有催办记录，再按问题决定是否检索条款。 |
| Plan-and-Execute | Skill 提供短任务的固定步骤，运行时按事实跳过用不到的步骤。需要持久化并审批完整行动方案的业务再考虑官方 Plan Mode。 |
| ToT | 借鉴候选方案比较。Java 给出有业务依据的选项，模型根据本轮问题选重点。候选范围是当前工单的有限操作。 |
| Reflexion | 借鉴当轮反馈修正。RAG 首次没命中时，允许模型换一组业务词再查。相同关键词复用结果，每轮最多访问 WeKnora 三次。 |
| 工具调用 | `Toolkit` 暴露查单、跟进评估、查规范和准备草稿，SSE 展示实际工具进度。 |
