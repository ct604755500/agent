package com.example.complaintassistant.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 启动时校验 Spring 绑定的模型凭据与调用参数。 */
@ConfigurationProperties("app.agent")
public record AgentProperties(
        String modelName,
        String apiKey,
        String baseUrl,
        Duration timeout,
        int maxTokens,
        double temperature) {
    public AgentProperties {
        if (modelName == null || modelName.isBlank()) {
            throw new IllegalArgumentException("app.agent.model-name 必须配置");
        }
        modelName = modelName.strip();
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("请配置 app.agent.api-key 或设置 DASHSCOPE_API_KEY");
        }
        apiKey = apiKey.strip();
        if (timeout == null
                || timeout.compareTo(Duration.ofSeconds(1)) < 0
                || timeout.compareTo(Duration.ofMinutes(2)) > 0)
            throw new IllegalArgumentException("app.agent.timeout 必须在 1s 到 2m 之间");
        if (maxTokens < 100
                || maxTokens > 8192
                || !Double.isFinite(temperature)
                || temperature < 0
                || temperature > 2)
            throw new IllegalArgumentException(
                    "app.agent.max-tokens 或 app.agent.temperature 配置不合法");
        if (baseUrl != null && !baseUrl.isBlank()) {
            URI uri = URI.create(baseUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getUserInfo() != null)
                throw new IllegalArgumentException("app.agent.base-url 必须为不包含账号密码的 HTTPS 地址");
        }
    }

    @Override
    public String toString() {
        return "AgentProperties[credentials=REDACTED]";
    }
}
