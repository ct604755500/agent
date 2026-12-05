package com.example.complaintassistant.config;

import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import org.springframework.stereotype.Component;

/** 根据启动配置装配当前服务使用的 DashScope 模型。 */
@Component
public class DashScopeModelFactory {
    /** 用 Spring 绑定的模型名、凭据和调用参数创建 DashScope 客户端。 */
    public Model create(AgentProperties properties) {
        String modelName = properties.modelName();
        // 项目配置允许带 dashscope: 前缀，客户端真正需要的是后面的模型名。
        if (modelName.startsWith("dashscope:")) {
            modelName = modelName.substring("dashscope:".length()).strip();
        }
        if (modelName.isEmpty()) {
            throw new IllegalArgumentException("app.agent.model-name 必须配置有效的 DashScope 模型名");
        }

        DashScopeChatModel.Builder builder =
                DashScopeChatModel.builder()
                        .apiKey(properties.apiKey())
                        .modelName(modelName)
                        .stream(true)
                        .enableThinking(false)
                        .defaultOptions(
                                GenerateOptions.builder()
                                        .temperature(properties.temperature())
                                        .maxTokens(properties.maxTokens())
                                        .executionConfig(
                                                ExecutionConfig.builder()
                                                        .timeout(properties.timeout())
                                                        .maxAttempts(1)
                                                        .build())
                                        .build());
        // 部署配置指定了地址才覆盖 SDK 默认端点。
        if (properties.baseUrl() != null && !properties.baseUrl().isBlank()) {
            builder.baseUrl(properties.baseUrl());
        }
        return builder.build();
    }
}
