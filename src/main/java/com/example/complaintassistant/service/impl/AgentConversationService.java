package com.example.complaintassistant.service.impl;

import com.example.complaintassistant.common.error.ApplicationException;
import com.example.complaintassistant.common.error.ErrorCode;
import com.example.complaintassistant.config.AgentProperties;
import com.example.complaintassistant.domain.model.ComplaintReminder;
import com.example.complaintassistant.domain.model.ComplaintStatus;
import com.example.complaintassistant.domain.model.ConversationContextHit;
import com.example.complaintassistant.domain.model.PolicyEvidence.Status;
import com.example.complaintassistant.domain.model.ReminderProposal;
import com.example.complaintassistant.infrastructure.agent.AgentStreamEventMapper;
import com.example.complaintassistant.infrastructure.agent.tool.ComplaintStatusTool;
import com.example.complaintassistant.infrastructure.agent.tool.PolicySearchTool;
import com.example.complaintassistant.infrastructure.agent.tool.ReminderPreparationTool;
import com.example.complaintassistant.infrastructure.context.OpenVikingStateStore;
import com.example.complaintassistant.service.ComplaintService;
import com.example.complaintassistant.service.ConversationService;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ModelException;
import io.agentscope.core.model.ModelHttpException;
import io.agentscope.core.model.transport.HttpTransportException;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.ConcurrentSessionModificationException;
import io.agentscope.harness.agent.HarnessAgent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import redis.clients.jedis.exceptions.JedisException;

/**
 * 一条消息从进入 Agent 到拿到回复、工单数据和规范出处的流程，在这里串起来。
 */
@Service
@RequiredArgsConstructor
public class AgentConversationService implements ConversationService {
    private static final Logger log = LoggerFactory.getLogger(AgentConversationService.class);

    private final AgentProperties properties;
    private final HarnessAgent agent;
    private final ComplaintService complaints;
    private final AgentStreamEventMapper eventMapper;

    /**
     * JSON 调用方等待同一条 Agent 事件流的最终业务结果。
     */
    @Override
    public Reply send(String userId, String sessionId, String content) {
        return execute(userId, sessionId, content, MDC.get("traceId"))
            .ofType(Completed.class)
            .map(Completed::reply)
            .single()
            .block();
    }

    /**
     * 页面逐条读取 SDK 事件。本轮业务处理成功后收到完成事件。
     */
    @Override
    public Flux<String> stream(String userId, String sessionId, String content, String traceId) {
        return execute(userId, sessionId, content, traceId)
            .mapNotNull(
                update ->
                    switch (update) {
                        case SdkEvent sdk -> eventMapper.toPublicEvent(sdk.event(), sdk.sessionId());
                        case Completed done -> completionEvent(done.reply());
                    })
            .onErrorResume(error -> Mono.just(errorEvent(error, traceId)))
            .map(ObjectNode::toString);
    }

    /**
     * 从共享存储拿回公开文字，从 PostgreSQL 拿回独立保存的催办卡片。
     */
    @Override
    public History history(String userId, String sessionId) {
        try {
            AgentState state =
                agent.getStateStore()
                    .get(userId, sessionId, "agent_state", AgentState.class)
                    .orElseThrow(
                        () ->
                            new ApplicationException(
                                ErrorCode.SESSION_NOT_FOUND, "会话不存在"));
            List<HistoryMessage> messages =
                state.getContext().stream()
                    .filter(AgentConversationService::isVisibleHistoryMessage)
                    .map(
                        message ->
                            new HistoryMessage(
                                message.getId(),
                                message.getRole()
                                    .name()
                                    .toLowerCase(Locale.ROOT),
                                message.getTextContent()))
                    .toList();
            List<Card> cards =
                complaints.findSessionReminders(userId, sessionId).stream()
                    .map(reminder -> new Card("reminder", reminder))
                    .toList();
            return new History(sessionId, messages, cards);
        } catch (RuntimeException failure) {
            throw translate(failure);
        }
    }

    /**
     * 持久化上下文中的系统消息、工具消息和内部补记只供 Agent 使用。
     */
    private static boolean isVisibleHistoryMessage(Msg message) {
        if (message.getMetadata() != null
            && Boolean.TRUE.equals(message.getMetadata().get(Msg.METADATA_SYNTHETIC))) {
            return false;
        }
        return (message.getRole() == MsgRole.USER
            || message.getRole() == MsgRole.ASSISTANT
            && !message.hasContentBlocks(ToolUseBlock.class))
            && !message.getTextContent().isBlank();
    }

    /**
     * 查找指定会话里的用户原话。搜索只需读存储，无需再调用模型。
     */
    @Override
    public List<ConversationContextHit> searchContext(
        String userId, String sessionId, String keyword) {
        if (!(agent.getStateStore() instanceof OpenVikingStateStore contextStore)) {
            throw new ApplicationException(ErrorCode.INFRASTRUCTURE_UNAVAILABLE, "未启用会话上下文搜索");
        }
        try {
            return contextStore.search(userId, sessionId, keyword);
        } catch (RuntimeException failure) {
            throw translate(failure);
        }
    }

    /**
     * 每个订阅执行一轮，结束时记录执行状态和耗时。
     */
    private Flux<TurnUpdate> execute(
        String userId, String sessionId, String content, String traceId) {
        return Flux.defer(
                () -> {
                    String activeSessionId =
                        sessionId == null ? UUID.randomUUID().toString() : sessionId;
                    long started = System.nanoTime();
                    return Mono.fromRunnable(
                            () -> {
                                if (sessionId != null
                                    && !agent.getStateStore()
                                    .exists(userId, sessionId)) {
                                    throw new ApplicationException(
                                        ErrorCode.SESSION_NOT_FOUND, "会话不存在");
                                }
                            })
                        .subscribeOn(Schedulers.boundedElastic())
                        .thenMany(
                            Flux.defer(
                                () ->
                                    runAgent(
                                        userId,
                                        activeSessionId,
                                        content)))
                        .doFinally(
                            signal ->
                                log.info(
                                    "Complaint agent turn: traceId={}, sessionId={}, signal={}, durationMs={}",
                                    traceId,
                                    activeSessionId,
                                    signal,
                                    (System.nanoTime() - started)
                                        / 1_000_000));
                })
            .onErrorMap(error -> translate(Exceptions.propagate(error)));
    }

    /**
     * 为本轮创建工具上下文，并取得 HarnessAgent 的真实事件流。
     */
    private Flux<TurnUpdate> runAgent(String userId, String sessionId, String content) {
        ComplaintStatusTool.Lookup lookup = new ComplaintStatusTool.Lookup(userId);
        PolicySearchTool.SearchContext policySearch = new PolicySearchTool.SearchContext();
        ReminderPreparationTool.Preparation preparation =
            new ReminderPreparationTool.Preparation(userId);
        RuntimeContext context =
            RuntimeContext.builder()
                .userId(userId)
                .sessionId(sessionId)
                .put(ComplaintStatusTool.Lookup.class, lookup)
                .put(PolicySearchTool.SearchContext.class, policySearch)
                .put(ReminderPreparationTool.Preparation.class, preparation)
                .build();
        AtomicReference<Msg> result = new AtomicReference<>();
        AtomicBoolean timedOut = new AtomicBoolean();
        Flux<AgentEvent> events = agent.streamEvents(new UserMessage(content.strip()), context);
        Flux<TurnUpdate> updates =
            events
                // 到期信号先取消 SDK 订阅，随后在完成段返回超时错误。
                .takeUntilOther(
                    Mono.delay(properties.timeout())
                        .doOnNext(ignored -> timedOut.set(true)))
                .map(
                    event -> {
                        if (event instanceof AgentResultEvent completed
                            && event.getSource() == null) {
                            result.set(completed.getResult());
                        }
                        return new SdkEvent(event, context.getSessionId());
                    });
        return updates.concatWith(
            Mono.fromCallable(
                    () -> {
                        if (timedOut.get()) {
                            throw new TimeoutException("Agent turn timed out");
                        }
                        return new Completed(
                            finish(
                                userId,
                                sessionId,
                                result.get(),
                                lookup,
                                policySearch,
                                preparation));
                    })
                .subscribeOn(Schedulers.boundedElastic()));
    }

    /**
     * SDK 完成会话保存后，从真实工具结果组装本轮业务输出。
     */
    private Reply finish(
        String userId,
        String sessionId,
        Msg response,
        ComplaintStatusTool.Lookup lookup,
        PolicySearchTool.SearchContext policySearch,
        ReminderPreparationTool.Preparation preparation) {
        ComplaintStatus complaint = lookup.result();
        ReminderProposal proposal = preparation.result();
        if (response == null || response.getTextContent().isBlank()) {
            throw new ApplicationException(ErrorCode.INVALID_MODEL_OUTPUT, "模型没有返回有效答复");
        }
        ComplaintReminder reminder =
            proposal == null || response.getGenerateReason() == GenerateReason.INTERRUPTED
                ? null
                : complaints.saveReminderDraft(userId, sessionId, proposal);
        return new Reply(
            sessionId, response.getTextContent(), complaint, policySearch.result(), reminder);
    }

    /**
     * 将已有业务结果作为可扩展的卡片随完成事件返回。
     */
    private ObjectNode completionEvent(Reply reply) {
        List<Card> cards = new ArrayList<>();
        if (reply.complaint() != null) {
            cards.add(new Card("complaint", reply.complaint()));
        }
        if (reply.policyEvidence().status() != Status.NOT_REQUESTED) {
            cards.add(new Card("policy_evidence", reply.policyEvidence()));
        }
        if (reply.reminder() != null) {
            cards.add(new Card("reminder", reply.reminder()));
        }
        return eventMapper.customEvent(
            "TURN_COMPLETED",
            Map.of("sessionId", reply.sessionId(), "text", reply.reply(), "cards", cards));
    }

    /**
     * HTTP 流已经开始时，使用同一连接报告业务错误。
     */
    private ObjectNode errorEvent(Throwable error, String traceId) {
        if (error instanceof ApplicationException failure) {
            return eventMapper.customEvent(
                "TURN_ERROR",
                Map.of("code", failure.code().name(), "message", failure.getMessage()));
        }
        log.error(
            "Agent stream failed: traceId={}, type={}",
            traceId,
            error.getClass().getSimpleName());
        return eventMapper.customEvent(
            "TURN_ERROR",
            Map.of("code", ErrorCode.INTERNAL_ERROR.name(), "message", "服务内部错误，请稍后重试"));
    }

    private sealed interface TurnUpdate permits SdkEvent, Completed {
    }

    private record SdkEvent(AgentEvent event, String sessionId) implements TurnUpdate {
    }

    private record Completed(Reply reply) implements TurnUpdate {
    }

    /**
     * 顺着异常原因查找具体问题，再转成前端能处理的业务错误码。
     */
    private RuntimeException translate(RuntimeException failure) {
        boolean modelFailure = false;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ApplicationException error) return error;
            if (cause instanceof ConcurrentSessionModificationException) {
                return new ApplicationException(ErrorCode.SESSION_MODIFIED, "会话刚有更新，请稍后重试");
            }
            if (cause instanceof JedisException || cause instanceof DataAccessException) {
                return new ApplicationException(
                    ErrorCode.INFRASTRUCTURE_UNAVAILABLE, "存储暂不可用，请稍后重试");
            }
            if (cause instanceof TimeoutException
                || cause instanceof java.net.http.HttpTimeoutException
                || cause instanceof java.net.SocketTimeoutException) {
                return new ApplicationException(ErrorCode.MODEL_TIMEOUT, "本轮处理超时，请稍后重试");
            }
            modelFailure |=
                cause instanceof ModelException
                    || cause instanceof ModelHttpException
                    || cause instanceof HttpTransportException;
        }
        return modelFailure
            ? new ApplicationException(ErrorCode.MODEL_UNAVAILABLE, "模型服务暂不可用，请稍后重试")
            : failure;
    }
}
