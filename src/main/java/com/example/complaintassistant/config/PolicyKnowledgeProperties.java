package com.example.complaintassistant.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/** 投诉规范检索使用的 WeKnora 服务地址、只读凭据与检索范围。 */
@ConfigurationProperties("app.policy-knowledge")
public record PolicyKnowledgeProperties(
        boolean enabled,
        String baseUrl,
        String apiKey,
        String knowledgeBaseId,
        int topK,
        double minScore,
        Duration timeout) {
    public PolicyKnowledgeProperties {
        if (topK < 1 || topK > 10) {
            throw new IllegalArgumentException("app.policy-knowledge.top-k 必须在 1 到 10 之间");
        }
        if (!Double.isFinite(minScore) || minScore < 0 || minScore > 1) {
            throw new IllegalArgumentException("app.policy-knowledge.min-score 必须在 0 到 1 之间");
        }
        if (timeout == null || timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("app.policy-knowledge.timeout 必须为正数");
        }
        if (enabled) {
            if (!StringUtils.hasText(baseUrl)
                    || !StringUtils.hasText(apiKey)
                    || !StringUtils.hasText(knowledgeBaseId)) {
                throw new IllegalArgumentException(
                        "启用规范检索时必须配置 WEKNORA_BASE_URL、WEKNORA_API_KEY 和 WEKNORA_KNOWLEDGE_BASE_ID");
            }
            baseUrl = baseUrl.strip();
            URI uri = URI.create(baseUrl);
            if (uri.getHost() == null
                    || !("https".equalsIgnoreCase(uri.getScheme())
                            || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getUserInfo() != null
                    || uri.getQuery() != null
                    || uri.getFragment() != null) {
                throw new IllegalArgumentException("WEKNORA_BASE_URL 必须为不含凭据、查询参数或片段的 HTTP(S) 地址");
            }
            apiKey = apiKey.strip();
            knowledgeBaseId = knowledgeBaseId.strip();
        }
    }

    @Override
    public String toString() {
        return "PolicyKnowledgeProperties[enabled=" + enabled + ", topK=" + topK + "]";
    }
}
