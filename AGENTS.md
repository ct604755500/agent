# 投诉助手开发约定

Java 开发以[阿里巴巴《Java 开发手册》](https://github.com/alibaba/p3c)为基本准则。新增和修改 Java 代码时，遵守适用的强制规约，优先采用手册中的推荐做法。涉及命名、接口设计、异常处理、日志、并发和数据库访问时，以对应规约为依据。因框架契约或项目约束需要采用不同做法时，说明具体原因。

Spring Bean 的必需依赖采用构造器注入。构造器只给 `final` 字段赋值时，用 Lombok 的 `@RequiredArgsConstructor` 生成。只有当 Spring 需要显式指定注入构造器时，才用 `onConstructor_ = @Autowired` 标注生成的构造器。有校验或初始化逻辑时，保留显式构造器并标注 `@Autowired`。

框架已提供满足业务需求的实现时，直接使用与项目版本匹配的官方模块。应用层负责编排业务，配置类负责装配官方组件。官方能力与需求有差异时，先说明具体差异，再决定扩展方式。

AgentScope 使用官方 RedisDistributedStore 提供共享工作区，应用复用 Spring Boot 解析的 Redis 连接信息装配官方组件。启用 OpenViking 后，通过 AgentStateStore 保存会话状态，Redis 作为旧会话迁移来源。HTTP 请求直接提交给 HarnessAgent，应用层不使用会话锁。

AgentScope 概念在请求、应用服务、SDK 调用和测试中沿用框架命名，例如 `sessionId`、`userId`、`sysPrompt`、`stateStore`。可空性和参数来源写在注释里。同一会话标识统一叫 `sessionId`；投诉单标识统一叫 `complaintId`。

通用组件和配置类以职责命名。投诉业务实体、业务工具及装配投诉专属 Agent 的配置可以使用 Complaint。可选能力在配置阶段选择实现，业务 Bean 通过 `@RequiredArgsConstructor` 注入其依赖。业务编号按接口和数据约定处理，保留大小写、前导零及原有分隔符，避免假定某种格式。
