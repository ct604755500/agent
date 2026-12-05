# 投诉会话上下文

启用 OpenViking 后，HarnessAgent 的续聊状态保存到 OpenViking。Redis 负责共享工作区并提供旧会话的迁移来源。WeKnora 负责检索投诉规范，工单实际进度从数据库按用户归属查询。

## 配置与启动

| 环境变量 | 用途 |
| --- | --- |
| OPENVIKING_ENABLED | 设为 true，启用会话存储和搜索 |
| OPENVIKING_BASE_URL | OpenViking 根地址，本机默认 http://127.0.0.1:1933 |
| OPENVIKING_API_KEY | OpenViking 用户 Key，通过 X-API-Key 认证 |
| OPENVIKING_NAMESPACE | 应用私有目录名，默认 complaint-assistant，支持 1 至 128 个英文字母、数字、连字符或下划线 |
| OPENVIKING_TIMEOUT | 单次 OpenViking 请求超时，默认 5s |

本地 Key 保存在 .local/openviking.clixml，由当前 Windows 用户加密。已有 WeKnora 本地配置时，运行 .\tools\start-with-weknora.ps1 会加载两份凭据，仍需原有模型配置和 PostgreSQL、Redis。IDE 直接启动时，把环境变量配置到运行配置中。正式部署通过部署平台注入应用自己的普通用户 Key，同一环境的各副本使用相同凭据和目录。

## 发消息、换节点续聊

1. Alice 向 POST /api/v1/complaint-assistant/messages 发送 {"content":"阳台窗框有渗水 (B区)。"}，联调请求头带 X-User-Id: alice。服务生成 sessionId。
2. AgentScope 用 userId 和 sessionId 定位 AgentState。回合结束后，OpenViking 通过 Content API 保存 SDK 所需的完整状态，同时保留可供关键词检索的用户原话。写入跳过语义和向量处理，续聊从原文恢复。
3. Alice 带上返回的 data.sessionId，再发送 {"sessionId":"上一步的会话 ID","content":"我又补交了一张照片。"}。即使请求进入另一个 Pod，也会从同一路径读取状态，把此前消息交给模型。工单工具仍会校验工单号是否来自该会话的用户消息，并按归属查询数据库。
4. 两个 Pod 如果同时基于同一个版本处理请求，OpenViking 通过 if_absent 或 expected_sha256 校验保护最终写入。发生冲突时返回 409 SESSION_MODIFIED。客户端对同一个会话应等当前回合完成后再发送下一条。

切换时先停掉使用旧配置的写入方，再启动启用 OpenViking 的全部副本。目标文件不存在时才读取 Redis 的旧数据，续聊后或首次搜索时按需迁移。OpenViking 超时、认证失败或服务故障返回 503。

## 查找用户此前提供的凭证或地点

调用 POST /api/v1/complaint-assistant/sessions/{sessionId}/context/search，联调请求头沿用 X-User-Id: alice，请求体为 {"keyword":"(B区)"}。

响应的 data 是数组，每项包含 content。支持 1 至 100 个字符的关键词，一次最多 10 条。括号等字符按字面匹配。未命中返回空数组，其他用户的会话和不存在的会话统一返回 404。

服务使用 OpenViking 的 grep，只搜索受当前用户会话范围约束的用户原话。模型答复和工具结果保存在 AgentState 供下一轮恢复。正式对外发布时，userId 由服务端从认证结果取得。

官方接口见 [Viking URI](https://docs.openviking.ai/en/concepts/04-viking-uri)、[Content API](https://docs.openviking.ai/en/api/12-content)、[检索 API](https://docs.openviking.ai/en/api/06-retrieval) 和 [认证](https://docs.openviking.ai/en/guides/04-authentication)。
