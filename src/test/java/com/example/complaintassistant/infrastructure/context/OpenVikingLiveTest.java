package com.example.complaintassistant.infrastructure.context;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import com.example.complaintassistant.common.error.ApplicationException;
import com.example.complaintassistant.common.error.ErrorCode;
import com.example.complaintassistant.config.AgentProperties;
import com.example.complaintassistant.domain.model.ConversationContextHit;
import com.example.complaintassistant.infrastructure.agent.AgentStreamEventMapper;
import com.example.complaintassistant.service.ComplaintService;
import com.example.complaintassistant.service.ConversationService.Reply;
import com.example.complaintassistant.service.impl.AgentConversationService;
import com.example.complaintassistant.support.FixedModel;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.ConcurrentSessionModificationException;
import io.agentscope.core.state.InMemoryAgentStateStore;
import io.agentscope.core.state.VersionedState;
import io.agentscope.harness.agent.HarnessAgent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;

@EnabledIfEnvironmentVariable(named = "OPENVIKING_TEST_API_KEY", matches = ".+")
class OpenVikingLiveTest {
    @TempDir Path workspace;
    private final ComplaintService complaints = mock(ComplaintService.class);
    private final AgentStreamEventMapper eventMapper =
            new AgentStreamEventMapper(new ObjectMapper());

    /** A 保存首轮，B 续聊并搜索，检查另一个用户拿同一个会话 ID 也读不到。 */
    @Test
    void changesNodesAndSearchesOnlyOwnedUserMessages() throws IOException {
        OpenVikingClient client = client();
        OpenVikingStateStore store =
                new OpenVikingStateStore(client, new InMemoryAgentStateStore(), new ObjectMapper());
        AgentProperties properties =
                new AgentProperties("fixture", "fixture", "", Duration.ofSeconds(20), 1000, 0);
        try (HarnessAgent nodeA = agent("a", store, new FixedModel("模型回复标记。"));
                HarnessAgent nodeB = agent("b", store, new FixedModel("模型回复标记。"))) {
            AgentConversationService serviceA =
                    new AgentConversationService(properties, nodeA, complaints, eventMapper);
            AgentConversationService serviceB =
                    new AgentConversationService(properties, nodeB, complaints, eventMapper);
            Reply first = serviceA.send("alice", null, "阳台窗框有渗水 (B区)。\n下雨时更明显。");
            Reply second = serviceB.send("alice", first.sessionId(), "我已补充一张照片。");
            assertEquals(first.sessionId(), second.sessionId());
            String key = OpenVikingStateStore.AGENT_STATE_KEY;
            VersionedState<AgentState> stored =
                    store.getVersioned("alice", first.sessionId(), key, AgentState.class);
            assertEquals(2, stored.version());
            assertTrue(
                    stored.value().getContext().stream()
                            .anyMatch(message -> message.getTextContent().contains("阳台窗框")));
            List<ConversationContextHit> hits =
                    serviceB.searchContext("alice", first.sessionId(), "(B区)");
            assertEquals(1, hits.size());
            assertTrue(hits.getFirst().content().contains("阳台窗框"));
            assertTrue(serviceB.searchContext("alice", first.sessionId(), "模型回复标记").isEmpty());
            assertEquals(
                    ErrorCode.SESSION_NOT_FOUND,
                    assertThrows(
                                    ApplicationException.class,
                                    () -> serviceB.searchContext("bob", first.sessionId(), "渗水"))
                            .code());
            assertEquals(
                    ErrorCode.SESSION_NOT_FOUND,
                    assertThrows(
                                    ApplicationException.class,
                                    () -> serviceB.send("bob", first.sessionId(), "查询"))
                            .code());
            assertTrue(store.listSessionIds("alice").contains(first.sessionId()));
            assertThrows(
                    ConcurrentSessionModificationException.class,
                    () -> store.saveIfVersion("alice", first.sessionId(), key, stored.value(), 1));
        } finally {
            client.delete(client.root(), true);
        }
    }

    /** 模拟以前用 Redis 保存的会话，第一次搜索时把原状态补到 OpenViking。 */
    @Test
    void migratesAnOwnedLegacyConversationBeforeSearching() {
        OpenVikingClient client = client();
        InMemoryAgentStateStore legacy = new InMemoryAgentStateStore();
        OpenVikingStateStore store = new OpenVikingStateStore(client, legacy, new ObjectMapper());
        String sessionId = UUID.randomUUID().toString();
        String key = OpenVikingStateStore.AGENT_STATE_KEY;
        legacy.save(
                "alice",
                sessionId,
                key,
                AgentState.builder().userId("alice").sessionId(sessionId).build());
        AgentState old = legacy.get("alice", sessionId, key, AgentState.class).orElseThrow();
        old.contextMutable().add(new UserMessage("纸质验收单已补交。"));
        legacy.save("alice", sessionId, key, old);
        try {
            assertEquals(
                    0, store.getVersioned("alice", sessionId, key, AgentState.class).version());
            assertEquals("纸质验收单已补交。", store.search("alice", sessionId, "验收单").getFirst().content());
            assertEquals(
                    1, store.getVersioned("alice", sessionId, key, AgentState.class).version());
            store.delete("alice", sessionId);
            assertTrue(store.get("alice", sessionId, key, AgentState.class).isEmpty());
        } finally {
            client.delete(client.root(), true);
        }
    }

    /** 让两个实例同时处理同一轮历史，检查最终只有一条新消息成功保存。 */
    @Test
    void overlappingTurnsDoNotOverwriteEachOther() throws Exception {
        OpenVikingClient client = client();
        InMemoryAgentStateStore legacy = new InMemoryAgentStateStore();
        OpenVikingStateStore storeA = new OpenVikingStateStore(client, legacy, new ObjectMapper());
        OpenVikingStateStore storeB = new OpenVikingStateStore(client, legacy, new ObjectMapper());
        AgentProperties properties =
                new AgentProperties("fixture", "fixture", "", Duration.ofSeconds(20), 1000, 0);
        CyclicBarrier bothLoaded = new CyclicBarrier(2);
        FixedModel fixture = new FixedModel("已记录。");
        Model concurrentModel =
                new Model() {
                    @Override
                    public Flux<ChatResponse> stream(
                            List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
                        if (messages.stream()
                                .anyMatch(message -> message.getTextContent().startsWith("并发"))) {
                            try {
                                // 两边都已读到旧版本才让模型返回，确保测到的是真正的并发写入。
                                bothLoaded.await(10, TimeUnit.SECONDS);
                            } catch (InterruptedException failure) {
                                Thread.currentThread().interrupt();
                                return Flux.error(failure);
                            } catch (BrokenBarrierException | TimeoutException failure) {
                                return Flux.error(failure);
                            }
                        }
                        return fixture.stream(messages, tools, options);
                    }

                    @Override
                    public String getModelName() {
                        return fixture.getModelName();
                    }
                };
        try (HarnessAgent nodeA = agent("overlap-a", storeA, concurrentModel);
                HarnessAgent nodeB = agent("overlap-b", storeB, concurrentModel);
                ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            AgentConversationService serviceA =
                    new AgentConversationService(properties, nodeA, complaints, eventMapper);
            AgentConversationService serviceB =
                    new AgentConversationService(properties, nodeB, complaints, eventMapper);
            String sessionId = serviceA.send("alice", null, "初始投诉。").sessionId();
            Future<String> a = callers.submit(() -> submit(serviceA, sessionId, "并发补充照片。"));
            Future<String> b = callers.submit(() -> submit(serviceB, sessionId, "并发补交凭证。"));
            assertEquals(
                    Set.of("OK", "SESSION_MODIFIED"),
                    Set.of(a.get(25, TimeUnit.SECONDS), b.get(25, TimeUnit.SECONDS)));
            assertEquals(1, serviceA.searchContext("alice", sessionId, "并发").size());
        } finally {
            client.delete(client.root(), true);
        }
    }

    private String submit(AgentConversationService service, String sessionId, String content) {
        try {
            service.send("alice", sessionId, content);
            return "OK";
        } catch (ApplicationException failure) {
            return failure.code().name();
        }
    }

    private HarnessAgent agent(String instance, OpenVikingStateStore store, Model model)
            throws IOException {
        return HarnessAgent.builder()
                .name("complaint-verification")
                .workspace(Files.createDirectories(workspace.resolve(instance)))
                .sysPrompt("你是投诉助手。")
                .model(model)
                .stateStore(store)
                .disableCompaction()
                .disableMemoryHooks()
                .disableTranscript()
                .disableWorkspaceContext()
                .disableAtPathExpansion()
                .disableSubagents()
                .enableAgentTracingLog(false)
                .build();
    }

    private OpenVikingClient client() {
        String url =
                System.getenv().getOrDefault("OPENVIKING_TEST_BASE_URL", "http://127.0.0.1:1933");
        OpenVikingClient client =
                new OpenVikingClient(
                        RestClient.builder()
                                .baseUrl(url)
                                .defaultHeader(
                                        "X-API-Key", System.getenv("OPENVIKING_TEST_API_KEY"))
                                .build(),
                        "complaint-test-" + UUID.randomUUID());
        client.prepare();
        return client;
    }
}
