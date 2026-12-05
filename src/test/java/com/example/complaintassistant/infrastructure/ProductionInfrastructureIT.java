package com.example.complaintassistant.infrastructure;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.complaintassistant.ComplaintAssistantApplication;
import com.example.complaintassistant.config.MemoryProperties;
import com.example.complaintassistant.domain.model.PolicyCitation;
import com.example.complaintassistant.domain.model.PolicyEvidence;
import com.example.complaintassistant.domain.model.PolicyEvidence.Status;
import com.example.complaintassistant.infrastructure.agent.tool.ReminderPreparationTool;
import com.example.complaintassistant.service.PolicyRetriever;
import com.example.complaintassistant.support.FixedModel;
import com.example.complaintassistant.support.FixtureModelConfiguration;
import com.example.complaintassistant.support.FixtureModelFactory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.CustomEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.shutdown.GracefulShutdownManager;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.skill.runtime.SkillLoadTool;
import io.agentscope.harness.agent.workspace.WorkspaceManager;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/** 真实 HTTP、Redis、PostgreSQL，模型和 WeKnora 使用可控响应。 */
@Import(FixtureModelConfiguration.class)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "app.agent.model-name=fixture",
            "app.agent.api-key=fixture-key",
            "app.agent.base-url=https://dashscope.aliyuncs.com/api/v1",
            "app.policy-knowledge.enabled=true",
            "app.policy-knowledge.base-url=http://127.0.0.1:1",
            "app.policy-knowledge.api-key=fixture-weknora-key",
            "app.policy-knowledge.knowledge-base-id=fixture-kb"
        })
class ProductionInfrastructureIT {
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.12");
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7.4.10")).withExposedPorts(6379);

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        if (Boolean.getBoolean("complaint.it.external")) {
            // 必须显式提供测试实例，以免误用 application.yml 中的业务库。
            for (String key :
                    List.of(
                            "spring.datasource.url",
                            "spring.datasource.username",
                            "spring.datasource.password",
                            "spring.data.redis.url")) {
                String envName = key.toUpperCase(java.util.Locale.ROOT).replace('.', '_');
                String value = java.util.Objects.requireNonNull(System.getenv(envName), envName);
                registry.add(key, () -> value);
            }
            return;
        }
        POSTGRES.start();
        REDIS.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add(
                "spring.data.redis.url",
                () -> "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379) + "/5");
    }

    @Autowired Environment environment;
    @Autowired JdbcTemplate database;
    @Autowired DataSource dataSource;
    @Autowired StringRedisTemplate redisStrings;
    @Autowired MemoryProperties memory;

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    com.example.complaintassistant.infrastructure.persistence.mapper.ComplaintStatusMapper
            complaints;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    PolicyRetriever policyRetriever;

    @Autowired FixtureModelFactory models;
    @Autowired ObjectMapper json;
    @Autowired HarnessAgent harness;
    @LocalServerPort int port;
    private final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    void awaitAgentCleanup() {
        await().atMost(Duration.ofSeconds(2))
                .untilAsserted(
                        () ->
                                assertEquals(
                                        0,
                                        GracefulShutdownManager.getInstance()
                                                .getActiveRequestCount()));
    }

    @Test
    void missingModelConfigurationPreventsStartup() {
        BeanCreationException failure =
                assertThrows(
                        org.springframework.beans.factory.BeanCreationException.class,
                        () -> {
                            try (ConfigurableApplicationContext peer =
                                    startPeer(Map.of("app.agent.model-name", ""))) {
                                fail("缺少模型名时应用不应启动");
                            }
                        });
        org.assertj.core.api.Assertions.assertThat(failure)
                .hasRootCauseMessage("app.agent.model-name 必须配置");
    }

    @Test
    void conversationAndWorkspaceSurviveANodeChange() throws Exception {
        seed("C1001", "alice");
        String firstMessage = "我先提供投诉单号 C1001";
        models.use(new FixedModel("已记下投诉单号。"));
        JsonNode first = data(post(port, "alice", Map.of("content", firstMessage)), 200);
        assertEquals("已记下投诉单号。", first.path("reply").asText());
        assertTrue(first.path("complaint").isNull());
        assertEquals("NOT_REQUESTED", first.at("/policyEvidence/status").asText());
        String sessionId = first.path("sessionId").asText();
        String stateKey = memory.keyPrefix() + "session:alice/" + sessionId + ":agent_state";
        String storedState = redisStrings.opsForValue().get(stateKey);
        assertNotNull(storedState);
        assertTrue(json.readTree(storedState).isObject());
        assertTrue(storedState.contains("C1001"));

        try (ConfigurableApplicationContext peer = startPeer()) {
            int remote = remotePort(peer);
            FixtureModelFactory peerModel = peer.getBean(FixtureModelFactory.class);
            peerModel.use(queryingModel("C1001", "售后服务部", firstMessage));
            String secondMessage = "现在处理到哪了";
            JsonNode answered =
                    data(
                            post(
                                    remote,
                                    "alice",
                                    Map.of("content", secondMessage, "sessionId", sessionId)),
                            200);
            assertEquals(sessionId, answered.path("sessionId").asText());
            assertEquals("C1001", answered.at("/complaint/complaintId").asText());
            assertEquals("PROCESSING", answered.at("/complaint/status").asText());
            assertEquals(2, peerModel.calls());
            assertEquals(
                    404,
                    post(remote, "bob", Map.of("content", "C1001", "sessionId", sessionId))
                            .statusCode());
            assertEquals(2, peerModel.calls());

            // 切回已经处理过首轮的实例，模型仍应读到另一个实例保存的第二轮。
            models.use(queryingModel("C1001", "售后服务部", secondMessage));
            JsonNode resumed =
                    data(
                            post(
                                    port,
                                    "alice",
                                    Map.of("content", "处理部门叫什么", "sessionId", sessionId)),
                            200);
            assertEquals("C1001", resumed.at("/complaint/complaintId").asText());
            assertEquals(2, models.calls());

            String path = "memory/" + sessionId + ".txt";
            RuntimeContext ctx =
                    RuntimeContext.builder().userId("alice").sessionId(sessionId).build();
            WorkspaceManager localWorkspace = harness.getWorkspaceManager();
            WorkspaceManager remoteWorkspace =
                    peer.getBean(HarnessAgent.class).getWorkspaceManager();
            assertNotEquals(localWorkspace.getWorkspace(), remoteWorkspace.getWorkspace());
            localWorkspace.writeUtf8WorkspaceRelative(ctx, path, "shared work data");
            assertEquals(
                    "shared work data", remoteWorkspace.readManagedWorkspaceFileUtf8(ctx, path));
        }
    }

    @Test
    void submitsOneReminderWhenTwoInstancesConfirmTheSameDraft() throws Exception {
        seed("C5001", "alice");
        String content = "请反馈投诉单 C5001 的处理进展。";
        JsonNode reply = prepareReminder("C5001", content, "READY_TO_CONFIRM");
        JsonNode draft = reply.path("reminder");
        assertEquals("DRAFT", draft.path("status").asText());
        assertEquals("C5001", draft.path("complaintId").asText());
        assertEquals(content, draft.path("content").asText());
        assertTrue(draft.path("reminderId").isNull());
        assertEquals(0, submittedRemindersFor("C5001"));

        String decisionPath = decisionPath(reply);
        try (ConfigurableApplicationContext peer = startPeer()) {
            int peerPort = remotePort(peer);
            assertError(
                    decide(peerPort, "bob", decisionPath, "CONFIRM"),
                    404,
                    "REMINDER_DRAFT_NOT_FOUND");
            String otherSessionPath =
                    decisionPath.replace(
                            reply.path("sessionId").asText(), UUID.randomUUID().toString());
            assertError(
                    decide(peerPort, "alice", otherSessionPath, "CONFIRM"),
                    404,
                    "REMINDER_DRAFT_NOT_FOUND");
            assertEquals(0, submittedRemindersFor("C5001"));
            Map<String, String> decision = Map.of("decision", "CONFIRM");
            var first =
                    http.sendAsync(
                            postRequest(port, decisionPath, "alice", decision),
                            HttpResponse.BodyHandlers.ofString());
            var retry =
                    http.sendAsync(
                            postRequest(peerPort, decisionPath, "alice", decision),
                            HttpResponse.BodyHandlers.ofString());

            JsonNode receipt = data(first.get(15, TimeUnit.SECONDS), 200);
            assertEquals(receipt, data(retry.get(15, TimeUnit.SECONDS), 200));
            assertEquals("SUBMITTED", receipt.path("status").asText());
            assertEquals(content, receipt.path("content").asText());
            String reminderId = receipt.path("reminderId").asText();
            assertEquals(reminderId, UUID.fromString(reminderId).toString());
            assertEquals(
                    reminderId,
                    database.queryForObject(
                            "select cast(reminder_id as text) from complaint_reminder where complaint_id = ?",
                            String.class,
                            "C5001"));
            assertEquals(1, submittedRemindersFor("C5001"));

            database.update(
                    "update complaint_ticket_snapshot set status = 'CLOSED' where complaint_id = ?",
                    "C5001");
            assertEquals(receipt, data(decide(port, "alice", decisionPath, "CONFIRM"), 200));
            assertEquals(2, models.calls());
            assertEquals(0, peer.getBean(FixtureModelFactory.class).calls());
        }
    }

    @Test
    void rechecksEligibilityAndKeepsACancelledDraftCancelled() throws Exception {
        seed("C5002", "alice");
        String content = "请反馈投诉单 C5002 的处理进展。";
        JsonNode draft = prepareReminder("C5002", content, "READY_TO_CONFIRM");
        String decisionPath = decisionPath(draft);
        database.update(
                "update complaint_ticket_snapshot set status = 'RESOLVED' where complaint_id = ?",
                "C5002");

        assertError(decide(port, "alice", decisionPath, "CONFIRM"), 409, "REMINDER_NOT_ALLOWED");
        JsonNode cancelled = data(decide(port, "alice", decisionPath, "CANCEL"), 200);
        assertEquals("CANCELLED", cancelled.path("status").asText());
        assertTrue(cancelled.path("reminderId").isNull());
        assertEquals(cancelled, data(decide(port, "alice", decisionPath, "CANCEL"), 200));
        assertError(
                decide(port, "alice", decisionPath, "CONFIRM"), 409, "REMINDER_ALREADY_DECIDED");
        assertEquals(0, submittedRemindersFor("C5002"));
        JsonNode rejected = prepareReminder("C5002", content, "REMINDER_NOT_ALLOWED");
        assertTrue(rejected.path("reminder").isNull());
    }

    @Test
    void confirmationCanBeRetriedAfterTheDatabaseTimesOut() throws Exception {
        seed("C5003", "alice");
        JsonNode draft = prepareReminder("C5003", "请更新投诉单 C5003 的进展。", "READY_TO_CONFIRM");
        String decisionPath = decisionPath(draft);
        try (Connection blocker = dataSource.getConnection()) {
            blocker.setAutoCommit(false);
            try (PreparedStatement lock =
                    blocker.prepareStatement(
                            "select complaint_id from complaint_ticket_snapshot where complaint_id = ? for update")) {
                lock.setString(1, "C5003");
                try (ResultSet matches = lock.executeQuery()) {
                    assertTrue(matches.next());
                }
                assertError(
                        decide(port, "alice", decisionPath, "CONFIRM"),
                        503,
                        "INFRASTRUCTURE_UNAVAILABLE");
            } finally {
                blocker.rollback();
            }
        }
        assertEquals(0, submittedRemindersFor("C5003"));
        JsonNode receipt = data(decide(port, "alice", decisionPath, "CONFIRM"), 200);
        assertEquals("SUBMITTED", receipt.path("status").asText());
        assertEquals(1, submittedRemindersFor("C5003"));
    }

    @Test
    void reminderToolRequiresAnIdentifierFromTheUsersMessages() throws Exception {
        seed("C5004", "alice");
        models.use(
                toolCallingModel(
                        ReminderPreparationTool.NAME,
                        Map.of("complaint_id", "C5004", "content", "希望尽快处理。"),
                        "COMPLAINT_ID_REQUIRED",
                        null));
        JsonNode reply = data(post(port, "alice", Map.of("content", "帮我催办。")), 200);
        assertTrue(reply.path("reminder").isNull());
        assertEquals(0, submittedRemindersFor("C5004"));
    }

    @Test
    void inaccessibleComplaintAndMissingComplaintHaveIdenticalReplyEvidence() throws Exception {
        seed("C1010", "alice");
        for (String id : List.of("C1010", "C1011")) {
            models.use(queryingModel(id, "NOT_FOUND", null));
            JsonNode reply = data(post(port, "bob", Map.of("content", "查一下投诉单 " + id)), 200);
            assertTrue(reply.path("complaint").isNull());
            assertEquals(2, models.calls());
        }
    }

    @Test
    void modelCannotChooseAnIdTheUserDidNotMention() throws Exception {
        seed("C1012", "alice");
        models.use(queryingModel("C1012", "COMPLAINT_ID_REQUIRED", null));
        JsonNode reply = data(post(port, "alice", Map.of("content", "查一下 ABC-C1012 的投诉")), 200);
        assertTrue(reply.path("complaint").isNull());
    }

    @Test
    void resolvesNumericAndUuidIdentifiersWithoutChangingTheirValue() throws Exception {
        for (String id :
                List.of(
                        "0001025",
                        "837Adfe5-7dc5-497a-b3d6-af52d71f15f1",
                        "837adfe57dc5497ab3d6af52d71f15f1")) {
            seed(id, "alice");
            String firstMessage = "投诉单号是" + id + "。";
            models.use(new FixedModel("已记下投诉单号。"));
            JsonNode first = data(post(port, "alice", Map.of("content", firstMessage)), 200);
            models.use(queryingModel(id, id, firstMessage));
            JsonNode result =
                    data(
                            post(
                                    port,
                                    "alice",
                                    Map.of(
                                            "content",
                                            "这单现在处理到哪了？",
                                            "sessionId",
                                            first.path("sessionId").asText())),
                            200);
            assertEquals(id, result.at("/complaint/complaintId").asText());
        }
    }

    @Test
    void lookupFailureReturns503AndNoComplaintFacts() throws Exception {
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("fixture"))
                .when(complaints)
                .findOwned("alice", "C1013");
        models.use(queryingModel("C1013", "COMPLAINT_LOOKUP_UNAVAILABLE", null));
        HttpResponse<String> response = post(port, "alice", Map.of("content", "请查 C1013"));
        assertEquals(503, response.statusCode(), response.body());
        assertEquals(
                "INFRASTRUCTURE_UNAVAILABLE", json.readTree(response.body()).path("code").asText());
    }

    @Test
    void combinedAnswerReturnsActualWorkOrderAndPolicyCitation() throws Exception {
        seed("C1020", "alice");
        when(policyRetriever.search("安装 漏水 售后"))
                .thenReturn(
                        new PolicyEvidence(
                                Status.FOUND,
                                List.of(
                                        new PolicyCitation(
                                                "DEMO-INSTALL",
                                                "学习示例·安装售后投诉处理",
                                                "demo-1",
                                                "2.1",
                                                "安装漏水的售后投诉，可补充漏水照片。"))));
        FixedModel model = spy(new FixedModel("工单事实：处理中。规范依据：学习示例。下一步建议：补充漏水照片。"));
        doAnswer(
                invocation -> {
                    List<String> evidence = toolOutputs(invocation.getArgument(0));
                    if (evidence.isEmpty()) {
                        return toolCall(
                                "lookup", "query_complaint", Map.of("complaint_id", "C1020"));
                    }
                    assertTrue(evidence.getFirst().contains("C1020"));
                    if (evidence.size() == 1) {
                        return toolCall(
                                "policy", "search_complaint_policy", Map.of("query", "安装 漏水 售后"));
                    }
                    assertTrue(evidence.get(1).contains("DEMO-INSTALL"));
                    return invocation.callRealMethod();
                })
                .when(model)
                .stream(any(), any(), any());
        models.use(model);

        JsonNode answer =
                data(post(port, "alice", Map.of("content", "查 C1020 的进度，安装漏水按售后规范该怎么处理？")), 200);
        assertEquals("C1020", answer.at("/complaint/complaintId").asText());
        assertEquals("FOUND", answer.at("/policyEvidence/status").asText());
        assertEquals("DEMO-INSTALL", answer.at("/policyEvidence/citations/0/documentId").asText());
        assertEquals("demo-1", answer.at("/policyEvidence/citations/0/version").asText());
        assertEquals("2.1", answer.at("/policyEvidence/citations/0/section").asText());
        assertTrue(answer.at("/policyEvidence/citations/0/excerpt").asText().contains("漏水"));
        assertEquals(3, models.calls());
    }

    @Test
    void policyQueryWithoutMatchesDoesNotReturnCitations() throws Exception {
        when(policyRetriever.search("冷链 冷藏车")).thenReturn(PolicyEvidence.empty(Status.NO_MATCH));
        FixedModel model = spy(new FixedModel("示例规范中没有找到冷链运输的处理依据。"));
        doAnswer(
                invocation -> {
                    List<String> evidence = toolOutputs(invocation.getArgument(0));
                    if (evidence.isEmpty()) {
                        return toolCall(
                                "policy", "search_complaint_policy", Map.of("query", "冷链 冷藏车"));
                    }
                    assertTrue(evidence.getFirst().contains("NO_MATCH"));
                    return invocation.callRealMethod();
                })
                .when(model)
                .stream(any(), any(), any());
        models.use(model);

        JsonNode answer = data(post(port, "alice", Map.of("content", "按规范冷链运输温控异常怎么处理？")), 200);
        assertTrue(answer.path("complaint").isNull());
        assertEquals("NO_MATCH", answer.at("/policyEvidence/status").asText());
        assertEquals(0, answer.at("/policyEvidence/citations").size());
        assertEquals(2, models.calls());
    }

    @Test
    void workspaceSkillIsDiscoveredAndLoadedOnlyForItsUser() throws Exception {
        String owner = "skill-owner";
        String skillName = "complaint-skill-fixture";
        String skillId = skillName + "_workspace-namespaced";
        String skillBody = "核对投诉发生时间和已提交的资料。";
        // 在 Agent 已启动后写入，以验证官方按请求发现技能的行为。
        RuntimeContext context = RuntimeContext.builder().userId(owner).build();
        harness.getWorkspaceManager()
                .writeUtf8WorkspaceRelative(
                        context,
                        "skills/" + skillName + "/SKILL.md",
                        """
                        ---
                        name: %s
                        description: 核对投诉资料的测试技能
                        ---
                        %s
                        """
                                .formatted(skillName, skillBody));

        for (String userId : List.of(owner, "skill-other-user")) {
            boolean canLoadSkill = owner.equals(userId);
            FixedModel model = spy(new FixedModel("已完成技能加载测试。"));
            doAnswer(
                    invocation -> {
                        List<Msg> messages = invocation.getArgument(0);
                        List<ToolSchema> tools = invocation.getArgument(1);
                        assertTrue(
                                tools.stream()
                                        .anyMatch(
                                                tool ->
                                                        SkillLoadTool.TOOL_NAME.equals(
                                                                tool.getName())));
                        List<String> evidence = toolOutputs(messages);
                        if (evidence.isEmpty()) {
                            assertEquals(
                                    canLoadSkill,
                                    messages.stream()
                                            .anyMatch(
                                                    message ->
                                                            message.getTextContent()
                                                                    .contains(skillId)));
                            return toolCall(
                                    "skill",
                                    SkillLoadTool.TOOL_NAME,
                                    Map.of("skillId", skillId, "path", "SKILL.md"));
                        }
                        String expected = canLoadSkill ? skillBody : "Skill not found";
                        assertTrue(evidence.getFirst().contains(expected), evidence.toString());
                        return invocation.callRealMethod();
                    })
                    .when(model)
                    .stream(any(), any(), any());
            models.use(model);
            data(post(port, userId, Map.of("content", "帮我核对投诉资料")), 200);
            assertEquals(2, models.calls());
        }
    }

    @Test
    void bundledSkillIsAvailableAndLoadsThroughTheSdkTool() throws Exception {
        models.use(
                toolCallingModel(
                        SkillLoadTool.TOOL_NAME,
                        Map.of("skillId", "complaint-follow-up_bundled", "path", "SKILL.md"),
                        "页面展示内容，由用户确认提交",
                        null));
        data(post(port, "alice", Map.of("content", "按投诉跟进流程帮我核对资料")), 200);
        assertEquals(2, models.calls());
    }

    @Test
    @Timeout(40)
    void streamsNativeTextBeforeModelCompletionAndRestoresHistory() throws Exception {
        Sinks.One<ChatResponse> lastChunk = Sinks.one();
        FixedModel model = spy(new FixedModel("unused"));
        doReturn(Flux.concat(Flux.just(textChunk("正在", null)), lastChunk.asMono()))
                .when(model)
                .stream(any(), any(), any());
        models.use(model);

        HttpResponse<InputStream> response =
                http.send(
                        streamRequest(port, "alice", "查看会话流"),
                        HttpResponse.BodyHandlers.ofInputStream());
        List<JsonNode> frames = new ArrayList<>();
        try (var body =
                new BufferedReader(
                        new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            assertEquals(200, response.statusCode());
            assertTrue(
                    response.headers()
                            .firstValue("Content-Type")
                            .orElseThrow()
                            .startsWith("text/event-stream"));
            assertEquals("no", response.headers().firstValue("X-Accel-Buffering").orElseThrow());
            assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
            JsonNode frame;
            do {
                frame = nextFrame(body);
                assertNotNull(frame, frames.toString());
                frames.add(frame);
            } while (!frame.path("type").asText().equals("TEXT_BLOCK_DELTA"));
            TextBlockDeltaEvent delta =
                    assertInstanceOf(
                            TextBlockDeltaEvent.class, json.treeToValue(frame, AgentEvent.class));
            assertEquals("正在", delta.getDelta());
            assertFalse(delta.getReplyId().isEmpty());
            assertFalse(delta.getBlockId().isEmpty());
            assertEquals(Sinks.EmitResult.OK, lastChunk.tryEmitValue(textChunk("回复。", "stop")));
            frames.addAll(remainingFrames(body));
        }

        List<String> types = frames.stream().map(frame -> frame.path("type").asText()).toList();
        assertEquals("AGENT_START", types.getFirst());
        assertTrue(types.contains("AGENT_RESULT"), types.toString());
        assertTrue(types.contains("AGENT_END"), types.toString());
        CustomEvent terminal =
                assertInstanceOf(
                        CustomEvent.class, json.treeToValue(frames.getLast(), AgentEvent.class));
        assertEquals("TURN_COMPLETED", terminal.getName(), frames.toString());
        JsonNode completed = frames.getLast().path("value");
        JsonNode started = frames.getFirst();
        String sessionId = completed.path("sessionId").asText();
        assertEquals(sessionId, started.path("sessionId").asText());
        assertEquals("正在回复。", completed.path("text").asText());

        JsonNode history = data(getHistory("alice", sessionId), 200);
        assertEquals("查看会话流", history.at("/messages/0/text").asText());
        assertEquals("正在回复。", history.at("/messages/1/text").asText());
        assertEquals(2, history.path("messages").size());
        assertEquals(404, getHistory("bob", sessionId).statusCode());
    }

    @Test
    void streamsToolProgressAndReturnsThePersistedReminderCard() throws Exception {
        String complaintId = "C6001";
        seed(complaintId, "alice");
        String content = "请反馈投诉单 C6001 的处理进展。";
        models.use(
                toolCallingModel(
                        ReminderPreparationTool.NAME,
                        Map.of("complaint_id", complaintId, "content", content),
                        "READY_TO_CONFIRM",
                        null));

        HttpResponse<String> response =
                http.send(
                        streamRequest(port, "alice", "帮我催办 " + complaintId),
                        HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        List<JsonNode> frames;
        try (var body = new BufferedReader(new StringReader(response.body()))) {
            frames = remainingFrames(body);
        }
        JsonNode toolStart = requireFrame(frames, "TOOL_CALL_START");
        ToolResultEndEvent toolEnd =
                assertInstanceOf(
                        ToolResultEndEvent.class,
                        json.treeToValue(
                                requireFrame(frames, "TOOL_RESULT_END"), AgentEvent.class));
        assertEquals(ReminderPreparationTool.NAME, toolStart.path("toolCallName").asText());
        assertEquals(toolStart.path("toolCallId").asText(), toolEnd.getToolCallId());
        assertFalse(toolStart.has("arguments"));
        assertFalse(response.body().contains("READY_TO_CONFIRM"));
        assertEquals("CUSTOM", frames.getLast().path("type").asText());
        assertEquals("TURN_COMPLETED", frames.getLast().path("name").asText(), frames.toString());
        JsonNode complete = frames.getLast().path("value");
        assertEquals("reminder", complete.at("/cards/0/type").asText());
        JsonNode draft = complete.at("/cards/0/data");
        assertEquals("DRAFT", draft.path("status").asText());
        assertEquals(content, draft.path("content").asText());
        JsonNode history = data(getHistory("alice", complete.path("sessionId").asText()), 200);
        assertEquals(draft.path("draftId"), history.at("/cards/0/data/draftId"));
        assertEquals(0, submittedRemindersFor(complaintId));
    }

    @Test
    @Timeout(25)
    void disconnectCancelsTheModelStream() throws Exception {
        CountDownLatch cancelled = new CountDownLatch(1);
        FixedModel model = spy(new FixedModel("unused"));
        doReturn(
                Flux.concat(Flux.just(textChunk("开始", null)), Flux.<ChatResponse>never())
                        .doOnCancel(cancelled::countDown))
                .when(model)
                .stream(any(), any(), any());
        models.use(model);

        HttpResponse<InputStream> response =
                http.send(
                        streamRequest(port, "alice", "停止这个会话流"),
                        HttpResponse.BodyHandlers.ofInputStream());
        try (var body =
                new BufferedReader(
                        new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            assertEquals(200, response.statusCode());
            JsonNode frame;
            do {
                frame = nextFrame(body);
                assertNotNull(frame);
            } while (!frame.path("type").asText().equals("TEXT_BLOCK_DELTA"));
        }
        assertTrue(cancelled.await(12, TimeUnit.SECONDS), "关闭 HTTP 流后应取消模型订阅");
    }

    @Test
    @Timeout(35)
    void timesOutAnOpenModelStreamAndReportsOneTerminalEvent() throws Exception {
        try (ConfigurableApplicationContext peer = startPeer(Map.of("app.agent.timeout", "1s"))) {
            FixedModel model = spy(new FixedModel("unused"));
            doReturn(Flux.<ChatResponse>never()).when(model).stream(any(), any(), any());
            peer.getBean(FixtureModelFactory.class).use(model);
            HttpResponse<String> response =
                    http.send(
                            streamRequest(remotePort(peer), "alice", "等待超时"),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            List<JsonNode> frames;
            try (var body = new BufferedReader(new StringReader(response.body()))) {
                frames = remainingFrames(body);
            }
            JsonNode terminal = frames.getLast();
            assertEquals("CUSTOM", terminal.path("type").asText());
            assertEquals("TURN_ERROR", terminal.path("name").asText(), frames.toString());
            assertEquals("MODEL_TIMEOUT", terminal.at("/value/code").asText());
            assertEquals(
                    1,
                    frames.stream()
                            .filter(frame -> frame.path("name").asText().startsWith("TURN_"))
                            .count());
        }
    }

    private static ChatResponse textChunk(String text, String finishReason) {
        return ChatResponse.builder()
                .id("stream-fixture")
                .content(List.of(TextBlock.builder().text(text).build()))
                .finishReason(finishReason)
                .build();
    }

    private HttpResponse<String> getHistory(String userId, String sessionId) throws Exception {
        return http.send(
                HttpRequest.newBuilder(
                                URI.create(
                                        "http://127.0.0.1:"
                                                + port
                                                + "/api/v1/complaint-assistant/sessions/"
                                                + sessionId
                                                + "/history"))
                        .timeout(Duration.ofSeconds(15))
                        .header("X-User-Id", userId)
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest streamRequest(int serverPort, String userId, String content)
            throws JsonProcessingException {
        return postRequest(serverPort, "/messages/stream", userId, Map.of("content", content));
    }

    private List<JsonNode> remainingFrames(BufferedReader reader) throws IOException {
        List<JsonNode> frames = new ArrayList<>();
        for (JsonNode frame; (frame = nextFrame(reader)) != null; ) {
            frames.add(frame);
        }
        return frames;
    }

    private JsonNode nextFrame(BufferedReader reader) throws IOException {
        StringBuilder data = new StringBuilder();
        for (String line; (line = reader.readLine()) != null; ) {
            assertFalse(line.startsWith("event:"), "事件类型应从 SDK JSON 的 type 字段取得");
            if (line.startsWith("data:")) {
                data.append(line.substring(5)).append('\n');
            } else if (line.isEmpty()) {
                String payload = data.toString();
                data.setLength(0);
                if (!payload.isBlank()) {
                    JsonNode event = json.readTree(payload);
                    assertTrue(event.isObject(), "SSE data 应是一条事件 JSON");
                    return event;
                }
            }
        }
        return null;
    }

    private static JsonNode requireFrame(List<JsonNode> frames, String type) {
        return frames.stream()
                .filter(frame -> frame.path("type").asText().equals(type))
                .findFirst()
                .orElseThrow(() -> new AssertionError("缺少 " + type + "，事件为 " + frames));
    }

    private JsonNode prepareReminder(String complaintId, String content, String expected)
            throws Exception {
        models.use(
                toolCallingModel(
                        ReminderPreparationTool.NAME,
                        Map.of("complaint_id", complaintId, "content", content),
                        expected,
                        null));
        return data(post(port, "alice", Map.of("content", "帮我催办工单 " + complaintId)), 200);
    }

    private String decisionPath(JsonNode reply) {
        return "/sessions/"
                + reply.path("sessionId").asText()
                + "/reminders/"
                + reply.at("/reminder/draftId").asText()
                + "/decision";
    }

    private HttpResponse<String> decide(
            int serverPort, String userId, String decisionPath, String decision) throws Exception {
        return http.send(
                postRequest(serverPort, decisionPath, userId, Map.of("decision", decision)),
                HttpResponse.BodyHandlers.ofString());
    }

    private void assertError(HttpResponse<String> response, int status, String code)
            throws JsonProcessingException {
        assertEquals(status, response.statusCode(), response.body());
        assertEquals(code, json.readTree(response.body()).path("code").asText());
    }

    private int submittedRemindersFor(String complaintId) {
        return database.queryForObject(
                "select count(*) from complaint_reminder where complaint_id = ? and status = 'SUBMITTED'",
                Integer.class,
                complaintId);
    }

    private FixedModel queryingModel(String id, String expected, String prior) {
        return toolCallingModel("query_complaint", Map.of("complaint_id", id), expected, prior);
    }

    private FixedModel toolCallingModel(
            String toolName, Map<String, String> arguments, String expected, String prior) {
        String toolCallId = "fixture-" + UUID.randomUUID();
        FixedModel model = spy(new FixedModel("已根据查询结果回复。"));
        doAnswer(
                invocation -> {
                    List<Msg> messages = invocation.getArgument(0);
                    List<ToolSchema> tools = invocation.getArgument(1);
                    Map<String, Set<String>> businessToolParameters =
                            Map.of(
                                    "query_complaint",
                                    Set.of("complaint_id"),
                                    "search_complaint_policy",
                                    Set.of("query"),
                                    ReminderPreparationTool.NAME,
                                    Set.of("complaint_id", "content"));
                    for (Map.Entry<String, Set<String>> entry : businessToolParameters.entrySet()) {
                        ToolSchema tool =
                                tools.stream()
                                        .filter(schema -> entry.getKey().equals(schema.getName()))
                                        .findFirst()
                                        .orElseThrow(
                                                () ->
                                                        new AssertionError(
                                                                "缺少业务工具 " + entry.getKey()));
                        Map<?, ?> parameters =
                                assertInstanceOf(Map.class, tool.getParameters().get("properties"));
                        assertEquals(entry.getValue(), parameters.keySet());
                    }
                    List<String> evidence = toolOutputs(messages, toolCallId);
                    if (!evidence.isEmpty()) {
                        assertTrue(
                                evidence.stream().anyMatch(text -> text.contains(expected)),
                                evidence.toString());
                        return invocation.callRealMethod();
                    }
                    if (prior != null) {
                        assertTrue(
                                messages.stream().anyMatch(m -> prior.equals(m.getTextContent())));
                    }
                    return toolCall(toolCallId, toolName, arguments);
                })
                .when(model)
                .stream(any(), any(), any());
        return model;
    }

    private List<String> toolOutputs(List<Msg> messages) {
        return toolOutputs(messages, null);
    }

    private List<String> toolOutputs(List<Msg> messages, String toolCallId) {
        return messages.stream()
                .flatMap(message -> message.getContentBlocks(ToolResultBlock.class).stream())
                .filter(block -> toolCallId == null || toolCallId.equals(block.getId()))
                .flatMap(block -> block.getOutput().stream())
                .filter(TextBlock.class::isInstance)
                .map(TextBlock.class::cast)
                .map(TextBlock::getText)
                .toList();
    }

    private Flux<ChatResponse> toolCall(String id, String name, Map<String, String> parameters)
            throws JsonProcessingException {
        ToolUseBlock call =
                ToolUseBlock.builder()
                        .id(id)
                        .name(name)
                        .content(json.writeValueAsString(parameters))
                        .build();
        return Flux.just(
                ChatResponse.builder()
                        .id("response-" + id)
                        .content(List.of(call))
                        .finishReason("tool_calls")
                        .build());
    }

    private void seed(String id, String userId) {
        database.update(
                "insert into complaint_ticket_snapshot values (?, ?, ?, ?, ?)",
                id,
                userId,
                "PROCESSING",
                "售后服务部",
                OffsetDateTime.parse("2026-12-01T10:00:00+08:00"));
    }

    private HttpResponse<String> post(int serverPort, String userId, Map<String, String> data)
            throws Exception {
        return http.send(
                postRequest(serverPort, "/messages", userId, data),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest postRequest(
            int serverPort, String path, String userId, Map<String, String> data)
            throws JsonProcessingException {
        URI uri =
                URI.create("http://127.0.0.1:" + serverPort + "/api/v1/complaint-assistant" + path);
        return HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("X-User-Id", userId)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data)))
                .build();
    }

    private JsonNode data(HttpResponse<String> response, int status) throws Exception {
        assertEquals(status, response.statusCode(), response.body());
        return json.readTree(response.body()).path("data");
    }

    private int remotePort(ConfigurableApplicationContext context) {
        return ((ServletWebServerApplicationContext) context).getWebServer().getPort();
    }

    private ConfigurableApplicationContext startPeer() throws Exception {
        return startPeer(Map.of());
    }

    private ConfigurableApplicationContext startPeer(Map<String, Object> overrides)
            throws Exception {
        Map<String, Object> properties = new HashMap<>();
        for (String key :
                List.of(
                        "spring.datasource.url",
                        "spring.datasource.username",
                        "spring.datasource.password",
                        "spring.data.redis.url",
                        "app.agent.model-name",
                        "app.agent.api-key",
                        "app.agent.base-url",
                        "app.policy-knowledge.enabled",
                        "app.policy-knowledge.base-url",
                        "app.policy-knowledge.api-key",
                        "app.policy-knowledge.knowledge-base-id")) {
            properties.put(key, environment.getRequiredProperty(key));
        }
        properties.put("server.port", "0");
        properties.put(
                "app.memory.workspace", Files.createTempDirectory("complaint-peer-").toString());
        properties.putAll(overrides);
        return new SpringApplicationBuilder(
                        ComplaintAssistantApplication.class, FixtureModelConfiguration.class)
                .initializers(
                        context ->
                                context.getEnvironment()
                                        .getPropertySources()
                                        .addFirst(
                                                new MapPropertySource(
                                                        "peer-infrastructure", properties)))
                .run();
    }
}
