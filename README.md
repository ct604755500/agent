# 投诉工单助手

用户可以用自然语言查询自己的投诉单、查看适用规范，以及准备并确认催办。查询和准备草稿的结果在同一个 HTTP 请求内返回。

## 本地运行

1. 使用 Java 21 和 Maven 3.9+。开发库复用虚拟机的 `WeKnora-postgres`，JDBC 连接到 `192.168.56.10:5432/complaint_assistant`，用户名为 `quality_agent`。本机 Redis 连接写在 `config/application.yml`。Agent 和 WeKnora 共用虚拟机 Redis 的密码，Agent 使用 `192.168.56.10:16379` 的 2 号库。
2. 配置 APP_AGENT_MODEL_NAME，例如 qwen-plus 或 dashscope:qwen-plus。凭据用 DASHSCOPE_API_KEY 或 APP_AGENT_API_KEY 注入。需要指定地域时配置 APP_AGENT_BASE_URL，并使用 DashScope 原生接口。缺少模型名或凭据时，应用启动失败。
3. 执行 `mvn verify`。运行 `tools/start-with-weknora.ps1` 时会从 `.local/postgres.clixml` 加载开发库密码。IDE 直接启动时设置 `SPRING_DATASOURCE_PASSWORD`。Flyway 在应用启动时按顺序应用尚未执行的数据库脚本。
4. 运行 [requests.http](requests.http) 验证已导入的开发工单。迁移过程和测试数据见 [第二阶段指南](docs/stage-2-guide.md)。

## 流式对话页面

应用启动后，打开 [本地对话页](http://127.0.0.1:8088/)。页面预填了开发数据里的联调用户 `customer-1`。依次发「查一下我的投诉进度」「C1001」「这单现在处理到哪了」，可以看到追问、查单和续聊。未配置 WeKnora 时，设置 `WEKNORA_ENABLED=false`，可独立练习工单查询和会话。

页面使用 `POST /api/v1/complaint-assistant/messages/stream` 接收 SSE。文字、工具执行进度和完成状态随 AgentScope 事件更新。可以停止生成或重试失败的输入。同一标签页刷新后会从服务端恢复已保存的消息和催办卡片。点「新建会话」或切换联调用户开始新会话。事件格式和接口顺序见 [流式对话指南](docs/streaming-guide.md)。

## 第五阶段的催办

发送「帮我催办 C1001，希望尽快反馈处理进展」。页面收到草稿后，核对工单号和正文，再点「确认提交」或「取消草稿」。提交后页面直接显示 PostgreSQL 保存的催办编号。条件、接口和重试行为见 [第五阶段指南](docs/stage-5-guide.md)。

## 接口与代码

流式接口和 JSON 接口 `POST /api/v1/complaint-assistant/messages` 都接收 `content` 和可选的 `sessionId`。首轮省略会话 ID，续聊传入服务返回的 ID。JSON 调用方可在同一个响应读取 `data.reply` 和业务结果。联调使用 `X-User-Id` 区分用户。

- `ConversationController` 校验请求，聊天流直接返回 `Flux<String>`，由 Spring 写成 SSE。每条非空 `data` 是公开的 AgentScope 事件 JSON。
- `AgentConversationService` 构造 `RuntimeContext`，订阅 HarnessAgent 事件并组装业务结果。
- `config` 包负责装配共享 Agent、模型、Redis、工具、内置 Skill 和可选知识索引。
- ComplaintStatusTool 从模型取得工单号，确认来自本会话用户消息，使用 user_id 和 complaint_id 查业务快照。查无记录和无权访问对外都是未找到。

投诉单号按业务原值在用户消息中核对并查库，支持数字、UUID 和普通字符串。工单数据由可信工单系统同步到 complaint_ticket_snapshot。本地示例使用测试记录。旧版数据库迁移及记录仍保留，新接口使用独立的 Redis 会话命名空间。此前同步订单分析的调用方需要迁移到新接口。

规范类问题可由 Agent 调用 `search_complaint_policy`。同一次响应的 `data.policyEvidence` 返回检索状态和本轮实际条款出处。按 [第三阶段指南](docs/stage-3-guide.md) 配置 WeKnora 知识库并体验工单事实与规范检索的组合。

启用 OpenViking 后，HarnessAgent 的续聊状态保存到 OpenViking。同一投诉会话可搜索用户之前提供的地点、凭证等描述。配置与联调步骤见 [投诉会话上下文指南](docs/openviking-context.md)。

## 多副本部署

- 所有副本使用同一个 PostgreSQL 服务、同一个 Redis 主服务端点、同一个 app.memory.key-prefix 和稳定的 Agent ID。每个副本的工作区模板可独立部署。AgentScope 2.0.4 按 RemoteFilesystemSpec 的路由规则将共享文件存进 Redis。
- Redis 在 `spring.data.redis` 下配置 `host`、`port`、`password` 和 `database`，本机使用默认账号。启用 TLS 时设置 `ssl.enabled`，部署也可使用 `spring.data.redis.url`。共享工作区由官方 RedisDistributedStore 管理。启用 OpenViking 时，各副本使用同一个 OpenViking 地址、用户和应用目录。
- 应用接到请求后直接调用 HarnessAgent，模型调用受 app.agent.timeout 限制。同一实例内同会话的调用由 SDK 串行，跨实例重叠提交没有应用层顺序保证。
- 默认使用 Redis 存取 AgentScope 会话状态。切换到 OpenViking 后，旧会话可按需迁移。共享工作区的 JSON 也由 SDK 处理。Redis 落盘由服务端负责，本地 Compose 使用 AOF、每秒同步及 `/data` 数据卷。生产 Redis 按业务要求设置持久化和备份。
- 镜像监听容器的 8088 端口，用于本地或内部联调。使用 /actuator/health/liveness 和 /actuator/health/readiness 做探测。

## 验证

- mvn verify 验证 HTTP 参数、请求追踪和 DashScope 配置。
- `mvn verify -Pintegration` 使用 Testcontainers 启动 PostgreSQL 和 Redis，验证 HTTP 流式输出、断连取消、超时、两节点续聊、工作区共享和催办确认幂等性。集成测试使用可控模型响应。若直接连接专用测试服务，设置 `SPRING_DATASOURCE_URL`、`SPRING_DATASOURCE_USERNAME`、`SPRING_DATASOURCE_PASSWORD` 和 `SPRING_DATA_REDIS_URL`，并加 `-Dcomplaint.it.external=true`。
- 实际 DashScope 行为按 [人工验收用例](docs/evaluation-cases.md) 检查。

官方配置依据见 [AgentScope 文件系统](https://java.agentscope.io/v2/zh/docs/harness/filesystem) 和 [版本匹配说明](docs/version-compatibility.md)。
