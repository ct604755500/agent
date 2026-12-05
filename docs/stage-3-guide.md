# 第三阶段：用 WeKnora 检索投诉处理规范

投诉助手通过 WeKnora 检索规范，由 AgentScope 结合本轮工单事实和检索片段生成答复。业务入口仍是 POST /api/v1/complaint-assistant/messages，data.complaint 返回业务快照，data.policyEvidence 返回本轮实际引用。

## 准备知识库

创建文档型知识库，为其设置可用的 Embedding 模型。将 [三条学习示例](weknora/complaint-policies-sample.json) 按条款分别导入为 Markdown，每篇只放一条规范。标题使用“文档标题【文档号|版本|条款号】”，例如“学习示例·安装售后投诉处理【DEMO-INSTALL|demo-1|2.1】”。正文放该条款的完整原文。正式资料应先通过业务审核。

对有标题层级的规范使用 WeKnora 的标题切分策略作为起点。对这三篇短文，每篇内容低于 512 字符，使用 512 字符的目标大小、0 字符重叠即可让每条正文完整入库。历史版本如果没有标题策略，仍可逐条独立导入。正式规范较长时，先按条款及小标题组织，再用分块预览确认适用条件、操作步骤和例外是否保留。 [WeKnora 分块策略](https://github.com/Tencent/WeKnora/blob/main/website-docs/06-development/03-extension-points.md)

本项目的 Windows 导入脚本使用 PowerShell 7。它会新建专用示例库、发布三条资料、等待索引并校验可检索的完整正文。使用当前工作空间已有的默认 Embedding 模型。若工作空间有多个候选模型且未设默认，调用时用 -EmbeddingModelId 选择模型 ID。脚本在 Windows 上把专用只读 Key 保存到 Git 忽略的 .local/weknora-sample.clixml，使用当前 Windows 用户的加密凭据格式。

```powershell
.\tools\import-weknora-sample.ps1 -BaseUrl <WeKnora地址> -Credential (Get-Credential)
.\tools\start-with-weknora.ps1
```

启动脚本会解密本机连接配置，并把凭据作为环境变量传给投诉助手。Spring Boot 继续按项目配置读取模型和业务数据库。

## 启用检索

给这一个知识库创建具备 retrieve 权限的 API Key，并在启动投诉助手前配置环境变量。

| 环境变量 | 用途 |
| --- | --- |
| WEKNORA_ENABLED | 默认开启，设为 false 可单独运行查单和会话 |
| WEKNORA_BASE_URL | WeKnora 服务地址，可带 /api/v1 后缀 |
| WEKNORA_API_KEY | 仅可读取目标知识库的密钥 |
| WEKNORA_KNOWLEDGE_BASE_ID | WeKnora 知识库 ID |

每次检索按 WeKnora 排名保留最多 3 条引用，HTTP 超时默认 5 秒。示例库用 0.6 作为最低分。实际校验时三条正例的首位分数为 0.76–0.82，冷链与报销两个无关问题的最高分低于 0.38。可通过 WEKNORA_MIN_SCORE 调整，0 表示不过滤。更换 Embedding、重排模型或语料后，用该库的正反例重新校准。应用调用 POST /api/v1/knowledge-search。 [WeKnora 检索接口](https://github.com/Tencent/WeKnora/blob/main/website-docs/04-api/01-api-overview.md)

## Java 接入方式

- **REST API**。本项目用 Spring `RestClient` 调用 `POST /api/v1/knowledge-search`，由适配器指定固定知识库、解析条款并返回统一的 `PolicyEvidence`。官方 SDK 清单列出 Go SDK，可直接用于 Go 服务。 [WeKnora API](https://github.com/Tencent/WeKnora/blob/main/website-docs/04-api/01-api-overview.md) · [官方客户端清单](https://github.com/Tencent/WeKnora#clients-and-integrations)
- **MCP**。支持内置 MCP Server 的部署可以创建 Streamable HTTP 端点，让 AgentScope 通过 MCP 接入检索工具。端点有独立的令牌、工具清单及知识库范围。 [WeKnora MCP 文档](https://github.com/Tencent/WeKnora/blob/main/website-docs/03-features/08-mcp.md)

Java 业务工具通过构造器依赖 `PolicyRetriever`。应用启动时选择 WeKnora 实现或返回 `DISABLED` 的实现。回应结构仍由业务服务掌握。若以后更换检索方式，沿用该接口即可。

## 检索状态

| data.policyEvidence.status | 含义 |
| --- | --- |
| NOT_REQUESTED | 本轮没有调用规范检索 |
| FOUND | 本轮取得可引用的检索片段 |
| NO_MATCH | WeKnora 没有命中，或所有候选都低于配置的最低分 |
| DISABLED | 该环境尚未启用规范库 |
| INVALID_QUERY | 空查询或查询长度超过限制 |
| UNAVAILABLE | WeKnora 请求失败或返回异常 |

可用“安装漏水，按售后规范该怎么处理”和“我可以怎么催办”分别验收条款定位。请求含工单时，Agent 先查工单，再用提取的主题关键词检索规范。没有填版本或条款号的文档，用 WeKnora 文档 ID 和分块索引定位。集成测试对 WeKnora 返回结果使用替身，HTTP 客户端测试用本机临时端口核对认证、查询范围和引用格式。
