package com.example.complaintassistant.config;

import static org.junit.jupiter.api.Assertions.*;

import com.example.complaintassistant.domain.model.PolicyCitation;
import com.example.complaintassistant.domain.model.PolicyEvidence.Status;
import com.example.complaintassistant.service.PolicyRetriever;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class WeKnoraPolicyRetrieverTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicReference<Request> request = new AtomicReference<>();
    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendsScopedSearchAndMapsSourcesInRankOrder() throws IOException {
        PolicyRetriever retriever =
                stub(
                        200,
                        """
                        {"success":true,"data":[
                          {"knowledge_id":"doc-1","knowledge_title":"学习示例·安装售后【DEMO-INSTALL|demo-1|2.1】",
                           "content":"安装漏水可补充照片。","chunk_index":0,"score":0.82},
                          {"knowledge_id":"doc-2","knowledge_title":"售后流程","content":"以工单为准。","chunk_index":4,"score":0.75},
                          {"knowledge_id":"doc-3","knowledge_title":"另一个条款","content":"其他文本。","chunk_index":0,"score":0.62}
                        ]}
                        """,
                        2);

        List<PolicyCitation> citations = retriever.search("安装 漏水").citations();
        assertEquals("POST", request.get().method());
        assertEquals("fixture-retrieve-key", request.get().apiKey());
        JsonNode body = request.get().body();
        assertEquals("安装 漏水", body.path("query").asText());
        assertEquals("fixture-kb", body.path("knowledge_base_ids").get(0).asText());
        assertEquals(2, citations.size());
        assertEquals("DEMO-INSTALL", citations.get(0).documentId());
        assertEquals("demo-1", citations.get(0).version());
        assertEquals("2.1", citations.get(0).section());
        assertEquals("安装漏水可补充照片。", citations.get(0).excerpt());
        assertEquals("doc-2", citations.get(1).documentId());
        assertNull(citations.get(1).version());
        assertEquals("分块索引 4", citations.get(1).section());
    }

    @Test
    void ignoresIncompleteMetadataSuffix() throws IOException {
        String title = "设备检查【区域说明】【DEMO|　|2.1】";
        PolicyRetriever retriever =
                stub(
                        200,
                        """
                        {"success":true,"data":[
                          {"knowledge_id":"ov-doc","knowledge_title":"%s",
                           "content":"查验设备后记录时间。","chunk_index":7,"score":0.82}
                        ]}
                        """
                                .formatted(title),
                        3);
        PolicyCitation citation = retriever.search("设备检查").citations().getFirst();
        assertEquals("ov-doc", citation.documentId());
        assertEquals(title, citation.title());
        assertNull(citation.version());
        assertEquals("分块索引 7", citation.section());
    }

    @Test
    void successfulEmptySearchReturnsNoCitations() throws IOException {
        PolicyRetriever retriever = stub(200, "{\"success\":true,\"data\":[]}", 3);
        assertEquals(Status.NO_MATCH, retriever.search("无匹配").status());
    }

    @Test
    void lowScoreHitsAreNotUsedAsEvidence() throws IOException {
        PolicyRetriever retriever =
                stub(
                        200,
                        """
                        {"success":true,"data":[{"knowledge_id":"doc-1","content":"弱相关片段","score":0.32}]}
                        """,
                        3);
        assertEquals(Status.NO_MATCH, retriever.search("冷链 温控异常").status());
    }

    @Test
    void upstreamFailureIsNotAnEmptySearch() throws IOException {
        PolicyRetriever retriever = stub(503, "{\"success\":false,\"message\":\"暂不可用\"}", 3);
        assertThrows(IOException.class, () -> retriever.search("安装"));
    }

    @Test
    void malformedSuccessfulResponseIsNotAnEmptySearch() throws IOException {
        PolicyRetriever retriever = stub(200, "{\"success\":true,\"data\":{}}", 3);
        assertThrows(IOException.class, () -> retriever.search("安装"));
    }

    @Test
    void disabledPolicyRetrievalWorksWithoutWeKnoraCredentials() throws IOException {
        PolicyKnowledgeProperties properties =
                new PolicyKnowledgeProperties(false, "", "", "", 3, 0.6, Duration.ofSeconds(5));
        PolicyRetriever retriever =
                new PolicyKnowledgeConfiguration()
                        .policyRetriever(properties, RestClient.builder());

        assertEquals(Status.DISABLED, retriever.search("安装 漏水").status());
    }

    private PolicyRetriever stub(int status, String response, int topK) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/api/v1/knowledge-search",
                exchange -> {
                    try (exchange) {
                        request.set(
                                new Request(
                                        exchange.getRequestMethod(),
                                        exchange.getRequestHeaders().getFirst("X-API-Key"),
                                        json.readTree(exchange.getRequestBody())));
                        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(status, bytes.length);
                        exchange.getResponseBody().write(bytes);
                    }
                });
        server.start();
        PolicyKnowledgeProperties properties =
                new PolicyKnowledgeProperties(
                        true,
                        "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1///",
                        "fixture-retrieve-key",
                        "fixture-kb",
                        topK,
                        0.6,
                        Duration.ofSeconds(2));
        return new PolicyKnowledgeConfiguration().policyRetriever(properties, RestClient.builder());
    }

    private record Request(String method, String apiKey, JsonNode body) {}
}
