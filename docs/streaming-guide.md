# AgentScope 2.0.4 流式对话

## 接口调用顺序

1. 页面向 `POST /api/v1/complaint-assistant/messages/stream` 提交 `content` 和可选的 `sessionId`，同时带上联调用户头 `X-User-Id`。首轮由后端生成会话 ID。
2. `ConversationController` 声明 `text/event-stream`，直接返回 `Flux<String>`。`AgentConversationService` 将输入封装为 `UserMessage`，在 `RuntimeContext` 设置 `userId`、`sessionId` 和本轮工具上下文。
3. `HarnessAgent.streamEvents(...)` 恢复会话、调用模型，按模型给出的工具调用执行 Java 方法，并流出新的模型回复。每轮结束时 SDK 保存会话状态。
4. 浏览器持续读取 SSE 并更新同一个回复气泡。应用保存本轮催办草稿后发送名为 `TURN_COMPLETED` 的 SDK `CustomEvent`，其中的卡片来自真实工具和业务服务。
5. 用户审阅催办后，页面调用 `POST /api/v1/complaint-assistant/sessions/{sessionId}/reminders/{draftId}/decision` 提交决定。页面直接展示后端返回的业务状态或催办编号。见 [第五阶段指南](stage-5-guide.md)。
6. 刷新页面时，浏览器用当前标签页保存的会话 ID 调用 `GET /api/v1/complaint-assistant/sessions/{sessionId}/history`。接口读取已保存的用户、助手消息和本会话的催办卡片。

## SSE 数据

每条非空 `data` 是一个 SDK 事件的 JSON。浏览器从 JSON 的 `type` 判断事件类型。文字增量在 `delta`，工具进度由调用标识和状态关联。工具细节由业务卡片提供，模型内部思考及工具原始参数、结果留在服务端。见 [AgentScope 2.0.4 事件类型](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.4/agentscope-core/src/main/java/io/agentscope/core/event/AgentEventType.java)。

```text
data:{"type":"TEXT_BLOCK_DELTA","replyId":"r1","blockId":"b1","delta":"投诉单正在处理。"}

data:{"type":"CUSTOM","name":"TURN_COMPLETED","value":{"sessionId":"8bc15642-2c42-4eed-ba07-6619f81d251a","text":"投诉单正在处理。","cards":[]}}

```

| 事件 | 字段 | 页面行为 |
| --- | --- | --- |
| `AGENT_START` | `replyId`，应用从 `RuntimeContext` 补齐 `sessionId` | 记住会话 ID |
| `TEXT_BLOCK_DELTA` | `replyId`、`blockId`、`delta` | 追加本次生成的文字 |
| `TOOL_CALL_START`、`TOOL_CALL_END` | `toolCallId`、`toolCallName` | 显示模型选择的工具 |
| `TOOL_RESULT_START`、`TOOL_RESULT_END` | `toolCallId`、`toolCallName`，结束时有 `state` | 更新同一条工具进度 |
| `AGENT_RESULT` | `result` 中的助手正文 | 对齐 SDK 的最终消息 |
| `CUSTOM`，`name` 为 `TURN_COMPLETED` | `value.sessionId`、`value.text`、`value.cards` | 显示工单、规范或催办卡片，标记完成 |
| `CUSTOM`，`name` 为 `TURN_ERROR` | `value.code`、`value.message` | 提示原因，保留输入供重试 |

应用在 Agent 结束并处理完业务结果后发出终止事件。模型的 `AGENT_RESULT` 提供最终正文。请求校验失败时，HTTP 仍可返回统一 JSON。见 [AgentScope 2.0.4 CustomEvent](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.4/agentscope-core/src/main/java/io/agentscope/core/event/CustomEvent.java)。

## 官方示例与项目写法

- Web 示例筛选 `TextBlockDeltaEvent` 并取 `getDelta()`，所以其 `Flux<String>` 每项是一段文字。项目的字符串是事件 JSON，页面从同一条连接取得文字、工具进度和业务结果。[StreamingWebExample](https://github.com/agentscope-ai/agentscope-java/blob/main/agentscope-examples/documentation/src/main/java/io/agentscope/examples/documentation2/streaming/StreamingWebExample.java)
- 生命周期示例通过事件对象取得增量、工具名、调用 ID 和执行状态。项目沿用这些字段。[AgentEventStreamExample](https://github.com/agentscope-ai/agentscope-java/blob/main/agentscope-examples/documentation/src/main/java/io/agentscope/examples/documentation2/streaming/AgentEventStreamExample.java)
- 控制台示例用 `stream()` 演示增量打印，完成消息无需再追加一遍。项目使用 `streamEvents()`，收到最终消息时校正已显示的正文。[StreamingConsoleExample](https://github.com/agentscope-ai/agentscope-java/blob/main/agentscope-examples/documentation/src/main/java/io/agentscope/examples/documentation2/streaming/StreamingConsoleExample.java)
- 工具示例区分工具主动推送的进度和交给模型的结果。项目的 2.0.4 依赖提供工具执行开始、结束和状态事件，可据此展示进度。[ToolStreamingExample](https://github.com/agentscope-ai/agentscope-java/blob/main/agentscope-examples/documentation/src/main/java/io/agentscope/examples/documentation2/streaming/ToolStreamingExample.java)

## 运行控制

- 停止生成会关闭本轮浏览器请求。服务端定期发出空的 SSE `data` 帧作为心跳，检测关闭后取消当前订阅。SDK 随之取消本轮执行。已经提交的业务结果仍可从历史读取。见 [SDK 的订阅清理](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.4/agentscope-core/src/main/java/io/agentscope/core/ReActAgent.java#L983-L1040)。
- 超时或失败保留输入。再次点发送会执行一轮新调用，已有的会话 ID 会继续使用。对同一个催办草稿重复确认时，返回同一个催办编号。
- 各副本通过共享状态存储恢复已保存的会话。当前流与本次 HTTP 请求绑定。排队、暂停和重启后继续执行属于 Durable 任务能力，本项目按选定的 2.0.4 范围提供会话恢复。
- 工具和 `complaint-follow-up` Skill 由后端在 `ComplaintAgentConfiguration` 装配。前端按事件展示进度。当前的业务确认项是催办草稿。

`requests.http` 中有流式请求和历史接口的调试示例。打开网页发送「查一下投诉单 C1001 的进度」，再说「帮我催办这单」，可以依次观察查单、续聊、生成草稿和确认提交。
