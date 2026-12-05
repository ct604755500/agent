package com.example.complaintassistant.infrastructure.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.AllToolsDeniedEvent;
import io.agentscope.core.event.CustomEvent;
import io.agentscope.core.event.RequireExternalExecutionEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.message.AssistantMessage;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ToolUseBlock;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 将 AgentScope 的事件投影成浏览器可以消费的公开数据。 */
@Component
@RequiredArgsConstructor
public class AgentStreamEventMapper {
    private final ObjectMapper json;

    /** 返回可展示的 SDK 事件。内部状态和原始工具参数留在服务端。 */
    public ObjectNode toPublicEvent(AgentEvent event, String sessionId) {
        return switch (event.getType()) {
            case AGENT_START -> startData(event, sessionId);
            case AGENT_END,
                    MODEL_CALL_START,
                    MODEL_CALL_END,
                    TEXT_BLOCK_START,
                    TEXT_BLOCK_DELTA,
                    TEXT_BLOCK_END,
                    TOOL_CALL_START,
                    TOOL_CALL_END,
                    TOOL_RESULT_START,
                    TOOL_RESULT_END,
                    EXCEED_MAX_ITERS ->
                    publicData(event);
            case AGENT_RESULT -> resultData((AgentResultEvent) event);
            case REQUIRE_USER_CONFIRM ->
                    toolRequestData(
                            event,
                            ((RequireUserConfirmEvent) event).getReplyId(),
                            ((RequireUserConfirmEvent) event).getToolCalls());
            case REQUIRE_EXTERNAL_EXECUTION ->
                    toolRequestData(
                            event,
                            ((RequireExternalExecutionEvent) event).getReplyId(),
                            ((RequireExternalExecutionEvent) event).getToolCalls());
            case ALL_TOOLS_DENIED ->
                    toolRequestData(
                            event, null, ((AllToolsDeniedEvent) event).getDeniedToolCalls());
            default -> null;
        };
    }

    /** 应用完成和失败沿用 SDK 的 CUSTOM 事件结构。 */
    public ObjectNode customEvent(String name, Map<String, Object> value) {
        return publicData(new CustomEvent(name, value));
    }

    /** 沿用 SDK 字段名，元数据仅供后端使用。 */
    private ObjectNode publicData(AgentEvent event) {
        ObjectNode data = json.valueToTree(event);
        data.remove("metadata");
        return data;
    }

    /** 2.0.4 的根 Agent 开始事件未填会话号，从本轮 RuntimeContext 补齐。 */
    private ObjectNode startData(AgentEvent event, String sessionId) {
        ObjectNode data = publicData(event);
        if (event.getSource() == null && !data.hasNonNull("sessionId")) {
            data.put("sessionId", sessionId);
        }
        return data;
    }

    /** 最终消息沿用 SDK 的 result 结构，正文之外的内部块由 Agent 自己保管。 */
    private ObjectNode resultData(AgentResultEvent event) {
        Msg result = event.getResult();
        Msg visible =
                AssistantMessage.builder()
                        .id(result.getId())
                        .name(result.getName())
                        .timestamp(result.getTimestamp())
                        .textContent(result.getTextContent())
                        .build();
        AgentEvent streamResult =
                new AgentResultEvent(event.getId(), event.getCreatedAt(), visible)
                        .withSource(event.getSource());
        return publicData(streamResult);
    }

    /** 需要外部响应或被拒绝的工具只展示调用标识和名称。 */
    private ObjectNode toolRequestData(
            AgentEvent event, String replyId, List<ToolUseBlock> toolCalls) {
        ObjectNode data = json.createObjectNode();
        data.put("type", event.getType().getValue());
        data.put("id", event.getId());
        data.put("createdAt", event.getCreatedAt());
        if (replyId != null) {
            data.put("replyId", replyId);
        }
        var calls = data.putArray("toolCalls");
        for (ToolUseBlock toolCall : toolCalls) {
            calls.addObject().put("id", toolCall.getId()).put("name", toolCall.getName());
        }
        return data;
    }
}
