package com.example.complaintassistant.config;

import com.example.complaintassistant.infrastructure.context.OpenVikingClient;
import com.example.complaintassistant.infrastructure.context.OpenVikingStateStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.DistributedStore;
import java.net.http.HttpClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** 在应用启动时决定会话状态存在哪里，然后交给 HarnessAgent 使用。 */
@Configuration(proxyBeanMethods = false)
public class OpenVikingConfiguration {
    /** 启用 OpenViking 后，新状态写到 OpenViking，旧会话可以继续从 Redis 读取。 */
    @Bean(destroyMethod = "")
    AgentStateStore conversationStateStore(
            OpenVikingProperties properties, DistributedStore distributedStore, ObjectMapper json) {
        if (!properties.enabled()) return distributedStore.agentStateStore();
        // 连接服务和等待响应分别设置超时，避免存储卡住时请求一直挂着。
        HttpClient transport = HttpClient.newBuilder().connectTimeout(properties.timeout()).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(transport);
        factory.setReadTimeout(properties.timeout());
        RestClient http =
                RestClient.builder()
                        .baseUrl(properties.baseUrl().toString())
                        .defaultHeader("X-API-Key", properties.apiKey())
                        .requestFactory(factory)
                        .build();
        OpenVikingClient openViking = new OpenVikingClient(http, properties.namespace());
        // 在接收请求前先访问私有目录，地址或 Key 有问题时启动就会发现。
        openViking.prepare();
        return new OpenVikingStateStore(openViking, distributedStore.agentStateStore(), json);
    }
}
