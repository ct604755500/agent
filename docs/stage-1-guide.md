# 跟踪一次 Agent 请求

在 ConversationController.send、AgentConversationService.send 和其中的 Agent 调用处打断点。用户文本先成为请求 DTO，再封装为 UserMessage。RuntimeContext 放入联调用的 userId 和稳定 sessionId，SDK 读取 Redis 对话状态。

例如提交“你好”或“帮我看看投诉进度”，观察模型如何回复或追问。POST 结束时直接收到完整答复和会话 ID。下一轮沿用该 ID。需要学习工具时，继续看 [投诉单查询](stage-2-guide.md)。
