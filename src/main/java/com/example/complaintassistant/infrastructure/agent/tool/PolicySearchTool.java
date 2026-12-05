package com.example.complaintassistant.infrastructure.agent.tool;

import com.example.complaintassistant.domain.model.PolicyCitation;
import com.example.complaintassistant.domain.model.PolicyEvidence;
import com.example.complaintassistant.domain.model.PolicyEvidence.Status;
import com.example.complaintassistant.service.PolicyRetriever;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** 供 Agent 根据业务关键词查找可引用的规范条款。 */
@Component
@ComplaintAgentTool
@RequiredArgsConstructor
public class PolicySearchTool {
    public static final String NAME = "search_complaint_policy";
    private static final int MAX_QUERY_LENGTH = 240;
    private static final Logger log = LoggerFactory.getLogger(PolicySearchTool.class);

    private final PolicyRetriever retriever;
    private final ObjectMapper json;

    /**
     * 模型拿到用户问题后，可以调用这个工具查实际条款，再根据条款组织回复。
     *
     * @param query 从问题中提取的少量业务关键词
     * @param context SDK 注入的本轮检索记录
     * @return 检索状态及实际匹配的条款
     */
    @Tool(name = NAME, description = "按少量业务关键词检索投诉处理规范及条款出处", readOnly = true)
    public Mono<ToolResultBlock> searchComplaintPolicy(
            @ToolParam(name = "query", description = "必要的主题关键词，如安装 漏水 售后，去掉人名、工单号与地址") String query,
            SearchContext context) {
        if (context == null) {
            return Mono.just(ToolResultBlock.error("POLICY_CONTEXT_UNAVAILABLE"));
        }
        return Mono.fromCallable(
                        () -> {
                            PolicyEvidence evidence = retrieve(query);
                            String payload = json.writeValueAsString(evidence);
                            context.record(evidence);
                            return ToolResultBlock.text(payload);
                        })
                // WeKnora 请求会等待 HTTP 响应，交给专门处理阻塞任务的线程池。
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(
                        IOException.class,
                        failure -> {
                            log.warn(
                                    "Complaint policy search failed: type={}",
                                    failure.getClass().getSimpleName());
                            context.record(PolicyEvidence.empty(Status.UNAVAILABLE));
                            return Mono.just(ToolResultBlock.error("POLICY_SEARCH_UNAVAILABLE"));
                        });
    }

    /** 校验关键词，再交给应用配置的规范检索实现。 */
    private PolicyEvidence retrieve(String query) throws IOException {
        if (query == null || query.isBlank() || query.length() > MAX_QUERY_LENGTH) {
            return PolicyEvidence.empty(Status.INVALID_QUERY);
        }
        return retriever.search(query.strip());
    }

    /** 单轮检索记录。模型一轮里查了多次时，把实际找到的条款合在一起。 */
    public static final class SearchContext {
        /** 没有命中条款时，按从低到高的优先级保留一个状态。 */
        private static final List<Status> EMPTY_RESULT_PRIORITY =
                List.of(
                        Status.NOT_REQUESTED,
                        Status.INVALID_QUERY,
                        Status.DISABLED,
                        Status.NO_MATCH,
                        Status.UNAVAILABLE);

        private final Set<PolicyCitation> citations = new LinkedHashSet<>();
        private Status emptyResultStatus = Status.NOT_REQUESTED;

        /** 同一轮的检索可能并行完成，这里只合并内存里的结果。 */
        private synchronized void record(PolicyEvidence evidence) {
            citations.addAll(evidence.citations());
            Status status = evidence.status();
            if (EMPTY_RESULT_PRIORITY.indexOf(status)
                    > EMPTY_RESULT_PRIORITY.indexOf(emptyResultStatus)) {
                emptyResultStatus = status;
            }
        }

        /** 返回实际命中的条款。没有条款时返回本轮保留的检索状态。 */
        public synchronized PolicyEvidence result() {
            Status status = citations.isEmpty() ? emptyResultStatus : Status.FOUND;
            return new PolicyEvidence(status, List.copyOf(citations));
        }
    }
}
