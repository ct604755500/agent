package com.example.complaintassistant.infrastructure.context;

import com.example.complaintassistant.common.error.ApplicationException;
import com.example.complaintassistant.common.error.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** 封装 OpenViking 的文件读写和关键词搜索，具体存哪些内容由状态存储类决定。 */
public final class OpenVikingClient {
    private static final Logger log = LoggerFactory.getLogger(OpenVikingClient.class);
    private static final Pattern PATH_SEGMENT = Pattern.compile("[A-Za-z0-9_-]{1,128}");

    private final RestClient http;
    private final String root;

    public OpenVikingClient(RestClient http, String namespace) {
        if (!isPathSegment(namespace)) {
            throw new IllegalArgumentException(
                    "OPENVIKING_NAMESPACE 必须是单个由字母、数字、连字符或下划线组成的目录名，长度最多 128");
        }
        this.http = http;
        // ~ 由 OpenViking 根据 API Key 解析，指向该服务用户自己的私有空间。
        this.root = "viking://~/resources/" + namespace;
    }

    /** 路径中的应用目录、会话和状态 key 都必须是可直接拼接的单个路径段。 */
    static boolean isPathSegment(String value) {
        return value != null && PATH_SEGMENT.matcher(value).matches();
    }

    public String root() {
        return root;
    }

    /** 启动时确认当前 Key 能访问应用自己的私有目录。 */
    public void prepare() {
        if (get("/fs/stat", root, Map.of()).isEmpty()) {
            mkdir(root);
        }
    }

    /** 建立目录。多个实例同时建目录时，确认目录已存在就可以接着执行。 */
    public void mkdir(String uri) {
        try {
            success(post("/fs/mkdir", Map.of("uri", uri)));
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 409
                    && get("/fs/stat", uri, Map.of()).isPresent()) {
                return;
            }
            throw unavailable("mkdir", failure);
        } catch (RestClientException failure) {
            throw unavailable("mkdir", failure);
        }
    }

    /** 读文件原文。保存下一版时，需要用相同的原文计算校验值。 */
    public Optional<String> read(String uri) {
        return get("/content/read", uri, Map.of("raw", true))
                .map(
                        result -> {
                            if (!result.isTextual()) throw unavailable("read", null);
                            return result.textValue();
                        });
    }

    /**
     * 写入一个状态文件。
     *
     * @param expectedSha 上次读到的文件摘要，首次建文件时传 null
     * @return 已保存返回 true，文件已被其他请求创建或修改时返回 false
     */
    public boolean write(String directory, String uri, String content, String expectedSha) {
        Map<String, Object> operation =
                new HashMap<>(Map.of("uri", uri, "content", content, "mode", "replace"));
        if (expectedSha == null) {
            operation.put("if_absent", true);
        } else {
            operation.put("expected_sha256", expectedSha);
        }
        // 会话下一轮要读原文，搜索也按字面匹配，所以这次写入无需刷新向量或生成摘要。
        try {
            JsonNode result =
                    success(
                            post(
                                    "/content/batch-write",
                                    Map.of(
                                            "root_uri",
                                            directory,
                                            "operations",
                                            List.of(operation),
                                            "defer_processing",
                                            true,
                                            "skip_conflicts",
                                            true,
                                            "wait",
                                            true)));
            // 跳过冲突时，OpenViking 也可能返回 HTTP 200。还要检查这次是否真的保存了文件。
            if (!result.path("conflicts").isArray()) throw unavailable("batch-write", null);
            if (!result.path("conflicts").isEmpty()) return false;
            int saved =
                    result.path("created").size()
                            + result.path("updated").size()
                            + result.path("unchanged").size();
            if (saved != 1) throw unavailable("batch-write", null);
            return true;
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 409) return false;
            throw unavailable("batch-write", failure);
        } catch (RestClientException failure) {
            throw unavailable("batch-write", failure);
        }
    }

    /** 按字面搜索指定前缀的行，最多返回 limit 条。 */
    public Optional<JsonNode> grepLinesContaining(
            String uri, String linePrefix, String keyword, int limit) {
        String pattern = "^" + escapeGrepLiteral(linePrefix) + ".*" + escapeGrepLiteral(keyword);
        return request(
                "grep",
                () ->
                        post(
                                "/search/grep",
                                Map.of(
                                        "uri",
                                        uri,
                                        "pattern",
                                        pattern,
                                        "case_insensitive",
                                        true,
                                        "node_limit",
                                        limit)));
    }

    /** OpenViking 使用 Rust 正则语法，按其元字符逐个转义字面内容。 */
    private static String escapeGrepLiteral(String value) {
        StringBuilder escaped = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if ("\\.^$|?*+()[]{}".indexOf(character) >= 0) {
                escaped.append('\\');
            }
            escaped.append(character);
        }
        return escaped.toString();
    }

    /** 分页列出目录里的条目，供上层读取会话 ID。 */
    public Optional<JsonNode> list(String uri, int offset, int limit) {
        return get("/fs/ls", uri, Map.of("simple", true, "offset", offset, "limit", limit));
    }

    /** 检查路径是否存在，上游服务报错时将异常交给调用方。 */
    public boolean exists(String uri) {
        return get("/fs/stat", uri, Map.of()).isPresent();
    }

    /** 删除文件或目录。删除整个会话目录时传入 recursive=true。 */
    public void delete(String uri, boolean recursive) {
        request(
                "delete",
                () ->
                        http.delete()
                                .uri(
                                        builder ->
                                                builder.path("/api/v1/fs")
                                                        .queryParam("uri", "{uri}")
                                                        .queryParam("recursive", recursive)
                                                        .build(uri))
                                .retrieve()
                                .body(JsonNode.class));
    }

    private Optional<JsonNode> get(String path, String uri, Map<String, ?> params) {
        return request(
                path,
                () ->
                        http.get()
                                .uri(
                                        builder -> {
                                            // 把 Viking URI 作为参数值编码，保留它原来的层级含义。
                                            builder.path("/api/v1" + path)
                                                    .queryParam("uri", "{uri}");
                                            params.forEach(builder::queryParam);
                                            return builder.build(uri);
                                        })
                                .retrieve()
                                .body(JsonNode.class));
    }

    private JsonNode post(String path, Object body) {
        return http.post()
                .uri("/api/v1" + path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class);
    }

    /** 统一判断请求结果。只有上游明确返回文件不存在，调用方才会收到空值。 */
    private Optional<JsonNode> request(String operation, Supplier<JsonNode> call) {
        try {
            return Optional.of(success(call.get()));
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 404 && isMissingFile(failure)) {
                return Optional.empty();
            }
            throw unavailable(operation, failure);
        } catch (RestClientException failure) {
            throw unavailable(operation, failure);
        }
    }

    private boolean isMissingFile(RestClientResponseException failure) {
        try {
            JsonNode body = failure.getResponseBodyAs(JsonNode.class);
            return body != null && "NOT_FOUND".equals(body.at("/error/code").asText());
        } catch (RestClientException | IllegalStateException malformed) {
            return false;
        }
    }

    /** HTTP 返回成功后，还要确认 OpenViking 报文里的操作状态。 */
    private JsonNode success(JsonNode response) {
        if (response == null || !"ok".equals(response.path("status").asText())) {
            throw unavailable("response", null);
        }
        return response.path("result");
    }

    private ApplicationException unavailable(String operation, RestClientException error) {
        String status =
                error instanceof RestClientResponseException response
                        ? Integer.toString(response.getStatusCode().value())
                        : "unavailable";
        // 排查时看操作和状态码就够了，避免日志带出投诉正文或凭据。
        log.warn("OpenViking request failed: operation={}, status={}", operation, status);
        return new ApplicationException(ErrorCode.INFRASTRUCTURE_UNAVAILABLE, "会话上下文存储暂不可用，请稍后重试");
    }
}
