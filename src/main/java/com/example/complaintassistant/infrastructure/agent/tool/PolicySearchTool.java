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
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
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
    private static final int MAX_SEARCHES_PER_TURN = 3;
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
        if (query == null || query.isBlank() || query.length() > MAX_QUERY_LENGTH) {
            return retrieve(PolicyEvidence.empty(Status.INVALID_QUERY), context);
        }
        String keywords = query.strip();
        return context.search(keywords, () -> searchKeywords(keywords, context));
    }

    /** 只有通过校验、且本轮未查过的关键词才会访问 WeKnora。 */
    private Mono<ToolResultBlock> searchKeywords(String keywords, SearchContext context) {
        return Mono.fromCallable(
                        () -> {
                            PolicyEvidence evidence = retriever.search(keywords);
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

    /** 无效关键词也要返回明确结果，方便模型补全输入。 */
    private Mono<ToolResultBlock> retrieve(PolicyEvidence evidence, SearchContext context) {
        return Mono.fromCallable(
                () -> {
                    String payload = json.writeValueAsString(evidence);
                    context.record(evidence);
                    return ToolResultBlock.text(payload);
                });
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

        private final Map<String, Mono<ToolResultBlock>> searches = new HashMap<>();
        private final Set<PolicyCitation> citations = new LinkedHashSet<>();
        private Status emptyResultStatus = Status.NOT_REQUESTED;

        /** 允许改写关键词。相同查询复用结果，并行调用也最多发出三次不同的查询。 */
        private synchronized Mono<ToolResultBlock> search(
                String keywords, Supplier<Mono<ToolResultBlock>> request) {
            Mono<ToolResultBlock> cached = searches.get(keywords);
            if (cached != null) {
                return cached;
            }
            if (searches.size() >= MAX_SEARCHES_PER_TURN) {
                return Mono.just(ToolResultBlock.text("POLICY_SEARCH_LIMIT_REACHED"));
            }
            Mono<ToolResultBlock> pending = request.get().cache();
            searches.put(keywords, pending);
            return pending;
        }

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
