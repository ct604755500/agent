# 版本匹配说明

## 官方来源与本项目选型

用户指定 Spring Boot 3.x 和 AgentScope 2.0.4。本项目使用 **Spring Boot 3.5.16 + AgentScope 2.0.4 + Java 21**。

需要区分官方源码构建基线和本项目选择的运行组合：

| 官方文件，固定 v2.0.4 标签 | 实际声明 |
| --- | --- |
| [第三方依赖 BOM](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.4/agentscope-dependencies-bom/pom.xml) | spring-boot.version=4.0.4；spring.version=7.0.7；reactor-bom.version=2025.0.2；jackson.version=2.21.1 |
| [Spring Boot starters 聚合 POM](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.4/agentscope-extensions/agentscope-spring-boot-starters/pom.xml) | spring-boot.version=4.0.3 |
| [官方示例聚合 POM](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.4/agentscope-examples/pom.xml) | spring.boot.version=4.0.4 |
| [Core 发布 POM](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-core/2.0.4/agentscope-core-2.0.4.pom) | Reactor Core=3.8.2，Jackson Databind=2.21.1 |

因此，不能把 Boot 3.5.16 称为“AgentScope 2.0.4 官方指定版本”。这是在用户要求 Boot 3.x 的条件下，基于 SDK 依赖声明进行选择并由本项目测试覆盖的组合。官方库声明了什么，并不等于所有可能的应用组合都经过官方认证。

## 为什么可以在本项目选择 Boot 3

本项目直接依赖 `agentscope-core`、`agentscope-harness`、`agentscope-extensions-redis` 和 `agentscope-extensions-model-dashscope`，手动装配 HarnessAgent，不依赖官方 Spring Boot starter、AG-UI WebFlux 集成或 Spring 7 的自动装配代码。

Spring Boot 3.5.16 使用 Spring Framework 6.2.19，保持其自有框架版本管理。SDK 的特定运行依赖单独核对：

| 依赖 | 本项目策略 |
| --- | --- |
| AgentScope | core、harness、Redis 扩展和模型适配器统一固定 2.0.4 |
| Spring Boot | 3.5.16，不混入 Boot 4 starter |
| Spring Framework | 保留 Boot 3 管理的 6.2.x，不直接导入 AgentScope 第三方 BOM 将其替换成 7.x |
| Jackson | 统一使用 `com.fasterxml.jackson` 的 Jackson 2；保留 Boot 3.5.16 管理的 2.21.4，比 SDK 编译版本 2.21.1 更新的补丁版本 |
| Reactor | 显式设置 reactor-bom.version=2025.0.2，对齐 SDK 的 Reactor Core 3.8.2，避免被 Boot 3 的默认管理降到 3.7.x |
| SnakeYAML | 显式设置 2.6，对齐 SDK 的依赖声明 |
| MyBatis-Plus | 3.5.19，使用 mybatis-plus-spring-boot3-starter |
| Flyway | 使用 Boot 3 管理的 flyway-core 和 PostgreSQL 扩展，不使用 Boot 4 模块化 starter |
| Testcontainers | 保留 Boot 3 管理的 1.21.4，与 AgentScope 2.0.4 官方测试 BOM 相同，采用 1.x PostgreSQL 模块和包名 |

Boot 3.5.16 的 Java/Maven 要求见 [Spring 官方系统要求](https://docs.spring.io/spring-boot/3.5/system-requirements.html)。MyBatis-Plus 对应 starter 见 [官方安装说明](https://baomidou.com/getting-started/install/)。

## 验证范围与后续升级

版本变更后必须执行 `tools/build.ps1 -Goals @('clean','verify')`，核对实际 Agent 结构化输出、DashScope 模型构建、HTTP 请求、Jackson 序列化、MyBatis/Flyway和异常处理。

测试通过表示本项目现有功能的本地验证结果，不代表所有 AgentScope 扩展都兼容 Boot 3。以后引入官方 Boot starter、MCP Web 传输、AG-UI 或其他 Spring 集成时，必须重新检查该扩展的依赖和运行要求。

真实 DashScope 调用和 PostgreSQL/Redis 集成仍需实际凭据与 Docker/中间件环境。这里不把这些未执行的验证视为通过。正式发布时还需检查 Spring 3.5 分支的维护支持和补丁供应策略，不能用 AgentScope 的依赖声明代替 Spring 的支持政策。
