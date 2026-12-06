package com.example.complaintassistant.infrastructure.agent.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.complaintassistant.domain.model.PolicyCitation;
import com.example.complaintassistant.domain.model.PolicyEvidence;
import com.example.complaintassistant.domain.model.PolicyEvidence.Status;
import com.example.complaintassistant.infrastructure.agent.tool.PolicySearchTool.SearchContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

class PolicySearchToolTest {
    @Test
    void preservesTheStatusWithHighestPriorityWhenNoSearchFindsCitations() {
        PolicySearchTool tool =
                new PolicySearchTool(
                        query -> {
                            if ("搜索失败".equals(query)) {
                                throw new IOException("fixture search failure");
                            }
                            return PolicyEvidence.empty(Status.NO_MATCH);
                        },
                        new ObjectMapper());
        SearchContext context = new SearchContext();
        assertEquals(Status.NOT_REQUESTED, context.result().status());

        tool.searchComplaintPolicy("搜索失败", context).block();
        tool.searchComplaintPolicy("未命中", context).block();
        tool.searchComplaintPolicy("", context).block();

        assertEquals(PolicyEvidence.empty(Status.UNAVAILABLE), context.result());
    }

    @Test
    void reusesRepeatedKeywordsAndLimitsDistinctRequests() {
        List<String> requests = new ArrayList<>();
        PolicySearchTool tool =
                new PolicySearchTool(
                        query -> {
                            requests.add(query);
                            return PolicyEvidence.empty(Status.NO_MATCH);
                        },
                        new ObjectMapper());
        SearchContext context = new SearchContext();
        for (String query : List.of("安装 漏水", " 安装 漏水 ", "安装", "售后", "保修")) {
            tool.searchComplaintPolicy(query, context).block();
        }
        assertThat(requests).containsExactly("安装 漏水", "安装", "售后");
        assertEquals(Status.NO_MATCH, context.result().status());
    }

    @Test
    void mergesDistinctCitationsFromParallelSearches() {
        PolicyCitation first = new PolicyCitation("DOC-1", "安装规范", "1", "2.1", "检查漏水");
        PolicyCitation second = new PolicyCitation("DOC-2", "售后规范", "1", "3.1", "记录进度");
        PolicySearchTool tool =
                new PolicySearchTool(
                        query ->
                                switch (query) {
                                    case "安装" -> new PolicyEvidence(Status.FOUND, List.of(first));
                                    case "售后" ->
                                            new PolicyEvidence(
                                                    Status.FOUND, List.of(first, second));
                                    default -> PolicyEvidence.empty(Status.UNAVAILABLE);
                                },
                        new ObjectMapper());
        SearchContext context = new SearchContext();

        Mono.when(
                        tool.searchComplaintPolicy("安装", context),
                        tool.searchComplaintPolicy("售后", context),
                        tool.searchComplaintPolicy("其他", context))
                .block();

        assertEquals(Status.FOUND, context.result().status());
        assertThat(context.result().citations()).containsExactlyInAnyOrder(first, second);
    }
}
