package com.example.complaintassistant.infrastructure.knowledge;

import com.example.complaintassistant.domain.model.PolicyCitation;
import com.example.complaintassistant.domain.model.PolicyEvidence;
import com.example.complaintassistant.domain.model.PolicyEvidence.Status;
import com.example.complaintassistant.service.PolicyRetriever;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** 读取 WeKnora 的检索片段，并转换为业务接口引用的规范条款。 */
@RequiredArgsConstructor
public final class WeKnoraPolicyRetriever implements PolicyRetriever {
    private static final int MAX_EXCERPT_LENGTH = 2000;

    private final RestClient client;
    private final String knowledgeBaseId;
    private final int topK;
    private final double minScore;

    /** 在配置指定的知识库里查规范，按返回顺序挑出可以引用的条款。 */
    @Override
    public PolicyEvidence search(String query) throws IOException {
        JsonNode response;
        try {
            response =
                    client.post()
                            .uri("/knowledge-search")
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(
                                    Map.of(
                                            "query",
                                            query,
                                            "knowledge_base_ids",
                                            List.of(knowledgeBaseId)))
                            .retrieve()
                            .body(JsonNode.class);
        } catch (RestClientException failure) {
            throw new IOException("WeKnora 检索请求失败", failure);
        }
        if (response == null || !response.path("success").asBoolean(false)) {
            throw new IOException("WeKnora 未返回成功的检索结果");
        }
        JsonNode hits = response.path("data");
        if (hits.isNull()) {
            return PolicyEvidence.empty(Status.NO_MATCH);
        }
        if (!hits.isArray()) {
            throw new IOException("WeKnora 检索结果格式异常");
        }

        // 用有顺序的集合去重，保留 WeKnora 给出的先后顺序。
        Set<PolicyCitation> citations = new LinkedHashSet<>();
        boolean hasUsableHit = false;
        for (JsonNode hit : hits) {
            String content = hit.path("content").asText("").strip();
            String knowledgeId = hit.path("knowledge_id").asText("").strip();
            JsonNode score = hit.path("score");
            if (content.isEmpty() || knowledgeId.isEmpty() || (minScore > 0 && !score.isNumber())) {
                continue;
            }
            // 结果字段齐全但分数太低可以正常跳过；字段都不齐全时，由下面统一报错。
            hasUsableHit = true;
            if (minScore > 0 && score.asDouble() < minScore) {
                continue;
            }
            // 限制引用的长度，给模型留出回答空间。按字符截断，避免切坏一个表情或生僻字。
            if (content.codePointCount(0, content.length()) > MAX_EXCERPT_LENGTH) {
                content = content.substring(0, content.offsetByCodePoints(0, MAX_EXCERPT_LENGTH));
            }
            citations.add(toCitation(hit, knowledgeId, content));
            if (citations.size() == topK) {
                break;
            }
        }
        if (!hits.isEmpty() && !hasUsableHit) {
            throw new IOException("WeKnora 检索结果缺少正文、知识 ID 或相关性分数");
        }
        return citations.isEmpty()
                ? PolicyEvidence.empty(Status.NO_MATCH)
                : new PolicyEvidence(Status.FOUND, List.copyOf(citations));
    }

    /** 从文档标题取出条款出处。普通标题则用知识 ID 和分块位置帮助定位。 */
    private static PolicyCitation toCitation(JsonNode hit, String knowledgeId, String content) {
        String title = hit.path("knowledge_title").asText("").strip();
        if (title.isEmpty()) {
            title = hit.path("knowledge_filename").asText(knowledgeId).strip();
        }
        int metadataStart = title.lastIndexOf('【');
        if (metadataStart > 0 && title.indexOf('】', metadataStart + 1) == title.length() - 1) {
            String[] fields =
                    StringUtils.delimitedListToStringArray(
                            title.substring(metadataStart + 1, title.length() - 1), "|");
            if (fields.length == 3
                    && StringUtils.hasText(fields[0])
                    && StringUtils.hasText(fields[1])
                    && StringUtils.hasText(fields[2])) {
                return new PolicyCitation(
                        fields[0].strip(),
                        title.substring(0, metadataStart).stripTrailing(),
                        fields[1].strip(),
                        fields[2].strip(),
                        content);
            }
        }

        JsonNode chunkIndex = hit.path("chunk_index");
        String section = chunkIndex.isIntegralNumber() ? "分块索引 " + chunkIndex.asText() : null;
        return new PolicyCitation(
                knowledgeId, title.isEmpty() ? knowledgeId : title, null, section, content);
    }
}
