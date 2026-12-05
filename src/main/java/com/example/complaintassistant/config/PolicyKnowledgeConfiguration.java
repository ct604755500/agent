package com.example.complaintassistant.config;

import com.example.complaintassistant.domain.model.PolicyEvidence;
import com.example.complaintassistant.domain.model.PolicyEvidence.Status;
import com.example.complaintassistant.infrastructure.knowledge.WeKnoraPolicyRetriever;
import com.example.complaintassistant.service.PolicyRetriever;
import java.net.http.HttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/** 装配调用 WeKnora 检索 API 的客户端。 */
@Configuration
public class PolicyKnowledgeConfiguration {

    /** 启动时选择检索实现。关闭检索时，查询直接返回已禁用状态。 */
    @Bean
    PolicyRetriever policyRetriever(
            PolicyKnowledgeProperties properties, RestClient.Builder clientBuilder) {
        if (!properties.enabled()) {
            return query -> PolicyEvidence.empty(Status.DISABLED);
        }
        JdkClientHttpRequestFactory requestFactory =
                new JdkClientHttpRequestFactory(
                        HttpClient.newBuilder().connectTimeout(properties.timeout()).build());
        requestFactory.setReadTimeout(properties.timeout());
        // 配置可以填服务根地址，也可以带 /api/v1，拼接口时统一成同一种形式。
        String baseUrl = StringUtils.trimTrailingCharacter(properties.baseUrl(), '/');
        String apiUrl = baseUrl.endsWith("/api/v1") ? baseUrl : baseUrl + "/api/v1";
        RestClient client =
                clientBuilder
                        .baseUrl(apiUrl)
                        .defaultHeader("X-API-Key", properties.apiKey())
                        .requestFactory(requestFactory)
                        .build();
        return new WeKnoraPolicyRetriever(
                client, properties.knowledgeBaseId(), properties.topK(), properties.minScore());
    }
}
