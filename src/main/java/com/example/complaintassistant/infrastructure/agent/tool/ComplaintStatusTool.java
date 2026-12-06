package com.example.complaintassistant.infrastructure.agent.tool;

import com.example.complaintassistant.common.error.ApplicationException;
import com.example.complaintassistant.common.error.ErrorCode;
import com.example.complaintassistant.domain.model.ComplaintFollowUp;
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

    public static final String FOLLOW_UP_NAME = "assess_complaint_follow_up";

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
        return query(complaintId, lookup, agentState, false);
    }

    /**
     * 读取工单事实、最近的本地催办记录和业务允许建议的下一步。
     *
     * @param complaintId 用户原话中的完整投诉单号
     * @param lookup SDK 注入的本轮查询记录
     * @param agentState SDK 注入的会话状态，用于核对单号来源
     * @return 本轮评估结果或明确的查询状态
     */
    @Tool(
            name = FOLLOW_UP_NAME,
            description = "为本人投诉单评估下一步，查询最新进展、已有催办记录和可选操作。仅查询，不会新建催办",
            readOnly = true,
            stateInjected = true)
    public Mono<ToolResultBlock> assessFollowUp(
            @ToolParam(name = "complaint_id", description = "用户选定的完整投诉单号，按原样传入") String complaintId,
            Lookup lookup,
            AgentState agentState) {
        return query(complaintId, lookup, agentState, true);
    }

    /** 两种查单共用用户身份、单号来源校验和单轮范围限制。 */
    private Mono<ToolResultBlock> query(
            String complaintId, Lookup lookup, AgentState agentState, boolean followUp) {
        String id = ComplaintIdMatcher.mentionedId(complaintId, agentState);
        if (lookup == null || id == null) {
            return Mono.just(ToolResultBlock.text("COMPLAINT_ID_REQUIRED"));
        }
        return lookup.execute(id, followUp, () -> fetchComplaint(id, lookup, followUp));
    }

    /** 向模型返回本次实际查询的数据，接口也能用同一份工单事实渲染卡片。 */
    private ToolResultBlock fetchComplaint(String id, Lookup lookup, boolean followUp) {
        try {
            if (followUp) {
                ComplaintFollowUp assessment = complaints.assessFollowUp(lookup.userId, id);
                lookup.result = assessment == null ? null : assessment.complaint();
                return ToolResultBlock.text(
                        assessment == null ? "NOT_FOUND" : json.writeValueAsString(assessment));
            }
            ComplaintStatus status = complaints.findOwned(lookup.userId, id);
            lookup.result = status;
            return ToolResultBlock.text(
                    status == null ? "NOT_FOUND" : json.writeValueAsString(status));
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
        private Mono<ToolResultBlock> statusResult;
        private Mono<ToolResultBlock> followUpResult;
        private volatile ComplaintStatus result;
        private volatile boolean failed;

        /** 同一轮锁定一张工单。同类查询重复调用时，用首次结果回答。 */
        private synchronized Mono<ToolResultBlock> execute(
                String id, boolean followUp, Callable<ToolResultBlock> query) {
            if (complaintId != null && !complaintId.equals(id)) {
                return Mono.just(ToolResultBlock.text("ONE_COMPLAINT_PER_MESSAGE"));
            }
            complaintId = id;
            if (followUp) {
                if (followUpResult == null) {
                    followUpResult =
                            Mono.fromCallable(query)
                                    .subscribeOn(Schedulers.boundedElastic())
                                    .cache();
                }
                return followUpResult;
            }
            if (statusResult == null) {
                statusResult =
                        Mono.fromCallable(query).subscribeOn(Schedulers.boundedElastic()).cache();
            }
            return statusResult;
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
