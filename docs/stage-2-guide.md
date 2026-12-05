# 从用户消息查到投诉状态

## 数据表如何准备

Spring Boot 启动时调用 Flyway。Flyway 读取 `src/main/resources/db/migration` 中的版本脚本，在新库按 V1 到 V6 依次执行。V6 创建当前查单使用的 `complaint_ticket_snapshot`。已执行的版本和脚本校验值记录在 `flyway_schema_history` 中。下次启动只执行新增的版本。相关行为见 [Flyway 迁移](https://documentation.red-gate.com/flyway/flyway-concepts/migrations)。

开发库 `complaint_assistant` 建在虚拟机现有的 `WeKnora-postgres` 实例中，使用已有账号 `quality_agent`。Windows 通过虚拟机的 Host-Only 地址 `192.168.56.10:5432` 连接，本地启动脚本从加密凭据读取密码。

[开发示例数据](../tools/dev-data/complaint-tickets.sql) 已导入这套开发库。比如 `customer-1` 可以查到 `C1001`，状态为处理中。用 `customer-2` 查询同一个单号，可以验证工单归属校验。新建其他开发库时，先跑完 Flyway，再单独执行这份示例 SQL。

## 跟一遍查单流程

1. 在 IDEA 打开 [requests.http](../requests.http)，填写本地联调用的用户编号，先发送“帮我看看投诉进度”。应回复需要投诉单号。响应保存返回的会话 ID。
2. 发送“C1001”。模型从本轮消息和对话上下文识别要查询的工单，调用 query_complaint。
3. 在 ComplaintStatusTool.queryComplaint 停下，观察模型传的 complaint_id，以及 SDK RuntimeContext 传的用户编号。
4. ComplaintStatusMapper 以两个字段一起查询。查询结果作为工具结果送回模型，最终答复通过这一轮 POST 返回。成功时 data.complaint 提供直接来自 PostgreSQL 的字段。

不同用户发送同一个工单号，未授权的一侧只能看到未找到。换一个实例请求同一会话时，请携带相同用户和 sessionId。本阶段每个同步 POST 只提交本轮的一条消息。上一轮返回后再发送下一轮，可从任一节点恢复已保存的上下文。
