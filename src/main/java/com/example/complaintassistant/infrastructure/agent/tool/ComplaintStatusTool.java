package com.example.complaintassistant.infrastructure.agent.tool;

import com.example.complaintassistant.common.error.ApplicationException;
import com.example.complaintassistant.common.error.ErrorCode;
import com.example.complaintassistant.domain.model.ComplaintStatus;
import com.example.complaintassistant.service.ComplaintService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import java.util.concurrent.Callable;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Agent 负责识别工单号，Java 负责验证来源、校验归属和查询。 */
@Component
@ComplaintAgentTool
@RequiredArgsConstructor
public class ComplaintStatusTool {
    public static final String NAME = "query_complaint";

    private final ComplaintService complaints;
    private final ObjectMapper json;

    /**
     * 查询当前用户的投诉单。AgentScope 注入本轮查询上下文和会话状态，模型提供投诉单号。
     *
     * @param complaintId 模型从用户输入中识别的投诉单号
     * @param lookup 本轮查询上下文，框架未提供时为 null
     * @param agentState SDK 已加载的状态，包含历史消息和当前用户输入
     * @return 工单事实或查询结果状态
     */
    @Tool(
            name = NAME,
            description = "查询当前用户的投诉单状态、处理部门及更新时间",
            readOnly = true,
            stateInjected = true)
    public Mono<ToolResultBlock> queryComplaint(
            @ToolParam(name = "complaint_id", description = "用户给出的完整投诉单号，按原样传入并保留大小写和前导零")
                    String complaintId,
            Lookup lookup,
            AgentState agentState) {
        String id = ComplaintIdMatcher.mentionedId(complaintId, agentState);
        if (lookup == null || id == null) {
            return Mono.just(ToolResultBlock.text("COMPLAINT_ID_REQUIRED"));
        }
        return lookup.execute(id, () -> fetchComplaint(id, lookup));
    }

    /** 调用业务服务后，把同一份事实交给模型和 HTTP 响应使用。 */
    private ToolResultBlock fetchComplaint(String id, Lookup lookup) {
        try {
            lookup.result = complaints.findOwned(lookup.userId, id);
            return ToolResultBlock.text(
                    lookup.result == null ? "NOT_FOUND" : json.writeValueAsString(lookup.result));
        } catch (DataAccessException | JsonProcessingException error) {
            lookup.failed = true;
            return ToolResultBlock.error("COMPLAINT_LOOKUP_UNAVAILABLE");
        }
    }

    /** 保存本轮的用户身份和查单结果，供同一轮的工具调用与接口响应使用。 */
    @RequiredArgsConstructor
    public static final class Lookup {
        private final String userId;
        private String complaintId;
        private Mono<ToolResultBlock> lookupResult;
        private volatile ComplaintStatus result;
        private volatile boolean failed;

        /** 同一轮重复查询同一单时复用查询结果。 */
        private synchronized Mono<ToolResultBlock> execute(
                String id, Callable<ToolResultBlock> query) {
            if (lookupResult == null) {
                complaintId = id;
                lookupResult =
                        Mono.fromCallable(query).subscribeOn(Schedulers.boundedElastic()).cache();
            }
            return complaintId.equals(id)
                    ? lookupResult
                    : Mono.just(ToolResultBlock.text("ONE_COMPLAINT_PER_MESSAGE"));
        }

        /** 真实记录独立于模型回复返回，查单故障统一由 HTTP 层报告。 */
        public ComplaintStatus result() {
            if (failed) {
                throw new ApplicationException(
                        ErrorCode.INFRASTRUCTURE_UNAVAILABLE, "工单查询暂不可用，请稍后重试");
            }
            return result;
        }
    }
}
