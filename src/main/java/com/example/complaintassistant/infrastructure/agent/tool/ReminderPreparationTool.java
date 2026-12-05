package com.example.complaintassistant.infrastructure.agent.tool;

import com.example.complaintassistant.common.error.ApplicationException;
import com.example.complaintassistant.common.error.ErrorCode;
import com.example.complaintassistant.domain.model.ReminderProposal;
import com.example.complaintassistant.service.ComplaintService;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 核验待催办工单和拟定正文，给本轮答复提供可审阅的内容。 */
@Component
@ComplaintAgentTool
@RequiredArgsConstructor
public class ReminderPreparationTool {
    public static final String NAME = "prepare_complaint_reminder";

    private final ComplaintService complaints;

    /**
     * 准备一份供用户确认的催办内容。
     *
     * @param complaintId 模型从用户原话中选定的完整投诉单号
     * @param content 模型根据已有事实拟定的催办正文
     * @param preparation SDK 注入的本轮准备记录
     * @param agentState SDK 注入的本轮会话状态
     * @return 可准备、缺少资料或业务拒绝的状态
     */
    @Tool(name = NAME, description = "核验当前用户的投诉单并准备待确认的催办内容", readOnly = true, stateInjected = true)
    public Mono<ToolResultBlock> prepareReminder(
            @ToolParam(name = "complaint_id", description = "用户明确选定的完整投诉单号，按原样传入")
                    String complaintId,
            @ToolParam(name = "content", description = "给用户审阅的催办正文，说明诉求并使用已确认的事实") String content,
            Preparation preparation,
            AgentState agentState) {
        String id = ComplaintIdMatcher.mentionedId(complaintId, agentState);
        if (preparation == null || id == null) {
            return Mono.just(ToolResultBlock.text("COMPLAINT_ID_REQUIRED"));
        }
        return Mono.fromCallable(() -> checkProposal(id, content, preparation))
                .subscribeOn(Schedulers.boundedElastic());
    }

    /** 业务服务校验工单归属和状态，本轮记录实际通过校验的草稿内容。 */
    private ToolResultBlock checkProposal(String id, String content, Preparation preparation) {
        try {
            ReminderProposal proposal = complaints.prepareReminder(preparation.userId, id, content);
            return ToolResultBlock.text(
                    preparation.record(proposal) ? "READY_TO_CONFIRM" : "ONE_REMINDER_PER_MESSAGE");
        } catch (ApplicationException error) {
            return ToolResultBlock.text(error.code().name());
        } catch (DataAccessException failure) {
            preparation.failed = true;
            return ToolResultBlock.error("REMINDER_PREPARATION_UNAVAILABLE");
        }
    }

    /** 同一轮答复展示一份草稿。重复提交相同目标和正文复用第一次准备的内容。 */
    @RequiredArgsConstructor
    public static final class Preparation {
        private final String userId;
        private final AtomicReference<ReminderProposal> proposal = new AtomicReference<>();
        private volatile boolean failed;

        /** 记录首份通过校验的内容。 */
        private boolean record(ReminderProposal candidate) {
            return proposal.compareAndSet(null, candidate) || candidate.equals(proposal.get());
        }

        /** 返回本轮通过校验的提案，未准备草稿时返回 null。 */
        public ReminderProposal result() {
            if (failed) {
                throw new ApplicationException(
                        ErrorCode.INFRASTRUCTURE_UNAVAILABLE, "催办校验暂不可用，请稍后重试");
            }
            return proposal.get();
        }
    }
}
