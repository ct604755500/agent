package com.example.complaintassistant.config;

import io.agentscope.core.model.Model;
import io.agentscope.core.skill.repository.FileSystemSkillRepository;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.extensions.redis.RedisDistributedStore;
import io.agentscope.harness.agent.DistributedStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import io.agentscope.harness.agent.skill.runtime.SkillLoadTool;
import io.agentscope.harness.agent.tools.ToolsConfig;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.SSLParameters;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.data.redis.RedisConnectionDetails;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.RedisClient;

/** 每个服务实例复用一个投诉 Agent。 */
@Configuration
public class ComplaintAgentConfiguration {
    /** 按 application.yml 的连接信息创建每个服务实例共用的 Jedis 客户端。 */
    @Bean(destroyMethod = "close")
    RedisClient agentRedis(RedisConnectionDetails connections, RedisProperties properties) {
        RedisConnectionDetails.Standalone endpoint = connections.getStandalone();
        Assert.state(
                endpoint != null
                        && connections.getCluster() == null
                        && connections.getSentinel() == null,
                "请在 spring.data.redis 下配置独立 Redis 实例");

        int timeout = timeoutMillis(properties.getTimeout());
        ConnectionPoolConfig pool = new ConnectionPoolConfig();
        pool.setMaxWait(Duration.ofMillis(timeout));
        String username = connections.getUsername();
        String password = connections.getPassword();
        SslBundle bundle = endpoint.getSslBundle();
        SSLParameters tls = new SSLParameters();
        tls.setEndpointIdentificationAlgorithm("HTTPS");

        return RedisClient.builder()
                .hostAndPort(endpoint.getHost(), endpoint.getPort())
                .poolConfig(pool)
                .clientConfig(
                        DefaultJedisClientConfig.builder()
                                .user(StringUtils.hasText(username) ? username : null)
                                .password(StringUtils.hasLength(password) ? password : null)
                                .database(endpoint.getDatabase())
                                .connectionTimeoutMillis(
                                        timeoutMillis(properties.getConnectTimeout()))
                                .socketTimeoutMillis(timeout)
                                .ssl(
                                        bundle != null
                                                || properties.getSsl().isEnabled()
                                                || StringUtils.startsWithIgnoreCase(
                                                        properties.getUrl(), "rediss://"))
                                .sslParameters(tls)
                                .sslSocketFactory(
                                        bundle == null
                                                ? null
                                                : bundle.createSslContext().getSocketFactory())
                                .build())
                .build();
    }

    private static int timeoutMillis(Duration timeout) {
        return Math.toIntExact((timeout == null ? Duration.ofSeconds(2) : timeout).toMillis());
    }

    /** 按官方写法一次装好会话存储和共享工作区，前缀沿用项目当前配置。 */
    @Bean
    DistributedStore distributedStore(RedisClient redis, MemoryProperties memory) {
        return RedisDistributedStore.fromJedis(redis, memory.keyPrefix());
    }

    /** Spring 启动时创建一次 Agent。不同会话用各自的 RuntimeContext 调用它。 */
    @Bean(destroyMethod = "close")
    public HarnessAgent complaintAgent(
            AgentProperties properties,
            DashScopeModelFactory modelFactory,
            DistributedStore store,
            AgentStateStore conversationStateStore,
            MemoryProperties memory,
            @Qualifier("complaintToolkit") Toolkit toolkit)
            throws IOException {
        Model model = modelFactory.create(properties);
        Path workspace = Files.createDirectories(memory.workspace());
        String sysPrompt =
                new ClassPathResource("prompts/complaint-status-v2.txt")
                        .getContentAsString(StandardCharsets.UTF_8);
        List<String> toolNames = new ArrayList<>(toolkit.getToolNames());
        // 模型只能使用这里列出的业务工具。技能加载工具也要放进名单，具体技能由 SDK 按会话处理。
        toolNames.add(SkillLoadTool.TOOL_NAME);
        ToolsConfig tools = new ToolsConfig();
        tools.setAllow(toolNames);
        tools.setStrictAllow(true);
        tools.setDefaultToolsEnabled(false);
        return HarnessAgent.builder()
                .name("complaint-status")
                .workspace(workspace)
                .skillRepository(bundledSkills(workspace))
                .sysPrompt(sysPrompt)
                .model(model)
                // 给查单、加载 Skill 和补查规范留出步骤，也让跑偏的工具循环及时停下来。
                .maxIters(12)
                .toolkit(toolkit)
                .distributedStore(store)
                // 工作区仍走 Redis。这一行单独指定会话状态使用哪个存储。
                .stateStore(conversationStateStore)
                .filesystem(new RemoteFilesystemSpec())
                .toolsConfig(tools)
                // 系统提示词来自项目文件。关闭工作区自动注入和 @路径展开，投诉文字就只作为聊天消息处理。
                .disableWorkspaceContext()
                .disableAtPathExpansion()
                .disableTranscript()
                .disableMemoryHooks()
                // 查单时要回头核对用户自己给过的单号。这里保留原始消息和工具结果，供后续轮次使用。
                .disableCompaction()
                .disableToolResultEviction()
                .enableAgentTracingLog(false)
                .disableSubagents()
                .build();
    }

    /** 从发布包部署固定 Skill，SDK 按现有工作区规则加载。 */
    private FileSystemSkillRepository bundledSkills(Path workspace) throws IOException {
        Path skills = workspace.resolve("bundled-skills");
        Path followUp = Files.createDirectories(skills.resolve("complaint-follow-up"));
        try (InputStream content =
                new ClassPathResource("skills/complaint-follow-up/SKILL.md").getInputStream()) {
            Files.copy(content, followUp.resolve("SKILL.md"), StandardCopyOption.REPLACE_EXISTING);
        }
        // 固定技能来源名，多个副本即使工作区路径不同也会得到相同的 skillId。
        return new FileSystemSkillRepository(skills, false, "bundled");
    }
}
