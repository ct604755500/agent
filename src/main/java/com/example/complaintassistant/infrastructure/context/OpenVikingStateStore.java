package com.example.complaintassistant.infrastructure.context;

import com.example.complaintassistant.common.error.ApplicationException;
import com.example.complaintassistant.common.error.ErrorCode;
import com.example.complaintassistant.domain.model.ConversationContextHit;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.ConcurrentSessionModificationException;
import io.agentscope.core.state.State;
import io.agentscope.core.state.VersionedState;
import io.agentscope.core.util.JsonUtils;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** 把 AgentScope 的会话状态存到 OpenViking。换一个服务实例处理下一轮时，也能接着聊。 */
public final class OpenVikingStateStore implements AgentStateStore {
    public static final String AGENT_STATE_KEY = "agent_state";
    private static final String USER_LINE = "USER ";
    private static final int SEARCH_LIMIT = 10;
    private static final int LIST_PAGE_SIZE = 1000;

    private final OpenVikingClient client;
    private final AgentStateStore legacy;
    private final ObjectMapper json;

    /** legacy 指向旧的 Redis 状态存储，供尚未迁移的会话读取。 */
    public OpenVikingStateStore(
            OpenVikingClient client, AgentStateStore legacy, ObjectMapper json) {
        this.client = client;
        this.legacy = legacy;
        this.json = json;
    }

    /** 让 AgentScope 读取状态时带上版本号，保存时按这个版本校验。 */
    @Override
    public boolean supportsVersioning() {
        return true;
    }

    /** 读取一项状态。调用方只需要消息等内容时，可以省去处理版本号。 */
    @Override
    public <T extends State> Optional<T> get(
            String userId, String sessionId, String key, Class<T> type) {
        return Optional.ofNullable(getVersioned(userId, sessionId, key, type).value());
    }

    /** 读取状态及它在 OpenViking 中的版本。文件尚未建立时，返回版本 0。 */
    @Override
    public <T extends State> VersionedState<T> getVersioned(
            String userId, String sessionId, String key, Class<T> type) {
        String path = file(userId, sessionId, key);
        Optional<Document> document = client.read(path).map(this::decode);
        if (document.isPresent()) {
            Document value = document.get();
            return new VersionedState<>(
                    JsonUtils.getJsonCodec().fromJson(value.payload(), type), value.version());
        }
        // 只有确认文件还没写到 OpenViking 才读 Redis。OpenViking 故障时要报错，否则会读到旧消息。
        return new VersionedState<>(legacy.get(userId, sessionId, key, type).orElse(null), 0);
    }

    /** 直接保存一项状态，写入时仍会检查文件在读写之间有没有变化。 */
    @Override
    public void save(String userId, String sessionId, String key, State value) {
        saveIfVersion(userId, sessionId, key, value, UNVERSIONED);
    }

    /** 按调用方读到的版本保存。版本已变化时抛出并发修改异常。 */
    @Override
    public long saveIfVersion(
            String userId, String sessionId, String key, State value, long expectedVersion) {
        List<Msg> history =
                value instanceof AgentState agentState ? agentState.getContext() : List.of();
        return saveDocument(userId, sessionId, key, value, history, expectedVersion);
    }

    /** 将同一个 key 下的整组状态写进一个文件。 */
    @Override
    public void save(String userId, String sessionId, String key, List<? extends State> values) {
        saveDocument(userId, sessionId, key, values, List.of(), UNVERSIONED);
    }

    /** 写入状态、版本号和可供搜索的用户消息，成功后返回新版本。 */
    private long saveDocument(
            String userId,
            String sessionId,
            String key,
            Object value,
            List<Msg> history,
            long expectedVersion) {
        String directory = directory(userId, sessionId);
        String path = file(userId, sessionId, key);
        Optional<String> current = client.read(path);
        long version = current.map(this::decode).map(Document::version).orElse(0L);
        // 例如 A 开始处理时读到版本 2，B 已经保存成了版本 3，A 这时就应该停下来。
        if (expectedVersion != UNVERSIONED && version != expectedVersion) {
            throw new ConcurrentSessionModificationException(
                    userId, sessionId, key, expectedVersion);
        }
        if (current.isEmpty() && !client.exists(directory)) {
            client.mkdir(directory);
        }
        long nextVersion = Math.incrementExact(version);
        // 上面的校验过了也可能有另一个实例抢先写入。所以把旧文件的 SHA-256 一起交给 OpenViking 校验。
        boolean written =
                client.write(
                        directory,
                        path,
                        encode(nextVersion, value, history),
                        current.map(OpenVikingStateStore::sha256).orElse(null));
        if (!written) {
            // 这个版本的 HarnessAgent 默认会在冲突后尝试覆盖。这里抛异常，让客户端重试这一轮。
            throw new ConcurrentSessionModificationException(userId, sessionId, key, version);
        }
        return nextVersion;
    }

    /** 读取一组状态，按 AgentScope 要求的类型还原每一项。 */
    @Override
    public <T extends State> List<T> getList(
            String userId, String sessionId, String key, Class<T> itemType) {
        Optional<String> current = client.read(file(userId, sessionId, key));
        if (current.isEmpty()) return legacy.getList(userId, sessionId, key, itemType);
        JsonNode values = parse(decode(current.get()).payload());
        if (!values.isArray()) throw invalidDocument();
        List<T> parsed = new ArrayList<>();
        for (JsonNode value : values) {
            parsed.add(JsonUtils.getJsonCodec().fromJson(value.toString(), itemType));
        }
        return List.copyOf(parsed);
    }

    /** 判断会话是否已有可恢复的状态，尚未迁移的会话从 Redis 确认。 */
    @Override
    public boolean exists(String userId, String sessionId) {
        return client.exists(file(userId, sessionId, AGENT_STATE_KEY))
                || legacy.exists(userId, sessionId);
    }

    /** 删除一个会话的全部状态，包括迁移前留下的 Redis 副本。 */
    @Override
    public void delete(String userId, String sessionId) {
        // 先删 Redis 副本。否则 OpenViking 文件删掉后，下一次读取又会把旧会话找回来。
        legacy.delete(userId, sessionId);
        client.delete(directory(userId, sessionId), true);
    }

    /** 只删指定 key 对应的状态，同会话的其他状态仍可读取。 */
    @Override
    public void delete(String userId, String sessionId, String key) {
        legacy.delete(userId, sessionId, key);
        client.delete(file(userId, sessionId, key), false);
    }

    /** 合并同一用户在 Redis 和 OpenViking 里的会话，已经迁移的会话只出现一次。 */
    @Override
    public Set<String> listSessionIds(String userId) {
        Set<String> sessions = new HashSet<>(legacy.listSessionIds(userId));
        for (int offset = 0; ; offset += LIST_PAGE_SIZE) {
            Optional<JsonNode> page = client.list(userDirectory(userId), offset, LIST_PAGE_SIZE);
            if (page.isEmpty()) return Set.copyOf(sessions);
            JsonNode entries = page.get();
            if (!entries.isArray()) throw invalidDocument();
            for (JsonNode entry : entries) {
                String name = entry.asText();
                if (name.endsWith("/")) name = name.substring(0, name.length() - 1);
                // OpenViking 可能返回完整路径，会话 ID 是最后一级目录名。
                name = name.substring(name.lastIndexOf('/') + 1);
                if (OpenVikingClient.isPathSegment(name)) sessions.add(name);
            }
            if (entries.size() < LIST_PAGE_SIZE) return Set.copyOf(sessions);
        }
    }

    /** 按字面关键词查找这位用户在指定会话里说过的话。 */
    public List<ConversationContextHit> search(String userId, String sessionId, String keyword) {
        String path = file(userId, sessionId, AGENT_STATE_KEY);
        // 路径同时包含用户和会话。只有这位用户的旧会话能从 Redis 迁过来搜索。
        if (!client.exists(path)) {
            AgentState state =
                    legacy.get(userId, sessionId, AGENT_STATE_KEY, AgentState.class)
                            .orElseThrow(
                                    () ->
                                            new ApplicationException(
                                                    ErrorCode.SESSION_NOT_FOUND, "会话不存在"));
            try {
                saveIfVersion(userId, sessionId, AGENT_STATE_KEY, state, 0);
            } catch (ConcurrentSessionModificationException alreadyMigrated) {
                // 可能是另一条续聊请求先保存了。直接搜索刚写好的文件就行。
            }
        }
        JsonNode result =
                client.grepLinesContaining(path, USER_LINE, keyword.strip(), SEARCH_LIMIT)
                        .orElseThrow(
                                () ->
                                        new ApplicationException(
                                                ErrorCode.SESSION_NOT_FOUND, "会话不存在"));
        if (!result.path("matches").isArray()) throw invalidDocument();
        List<ConversationContextHit> hits = new ArrayList<>();
        for (JsonNode match : result.path("matches")) {
            String content = match.path("content").asText();
            if (content.startsWith(USER_LINE)) {
                hits.add(new ConversationContextHit(content.substring(USER_LINE.length())));
                if (hits.size() == SEARCH_LIMIT) break;
            }
        }
        return List.copyOf(hits);
    }

    /** 第一行写版本，第二行写完整状态，其余各行留给关键词搜索。 */
    private String encode(long version, Object value, List<Msg> history) {
        try {
            // JSON 再包成一个字符串，即使原状态含有换行，也能完整放在文件第二行。
            String payload = json.writeValueAsString(JsonUtils.getJsonCodec().toJson(value));
            StringBuilder text = new StringBuilder().append(version).append('\n').append(payload);
            // 每条用户消息在搜索区占一行。合并换行只影响搜索，续聊读的仍是完整状态。
            for (Msg message : history) {
                if (message instanceof UserMessage && !message.getTextContent().isBlank()) {
                    text.append('\n')
                            .append(USER_LINE)
                            .append(message.getTextContent().replace('\r', ' ').replace('\n', ' '));
                }
            }
            return text.append('\n').toString();
        } catch (JsonProcessingException failure) {
            throw invalidDocument();
        }
    }

    /** 续聊只读前两行，取回版本号和 AgentScope 保存的原状态。 */
    private Document decode(String text) {
        int headerEnd = text.indexOf('\n');
        int payloadEnd = headerEnd < 0 ? -1 : text.indexOf('\n', headerEnd + 1);
        if (payloadEnd < 0) throw invalidDocument();
        try {
            long version = Long.parseLong(text.substring(0, headerEnd));
            JsonNode payload = parse(text.substring(headerEnd + 1, payloadEnd));
            if (version <= 0 || !payload.isTextual()) throw invalidDocument();
            return new Document(version, payload.textValue());
        } catch (NumberFormatException failure) {
            throw invalidDocument();
        }
    }

    private JsonNode parse(String payload) {
        try {
            return json.readTree(payload);
        } catch (JsonProcessingException failure) {
            throw invalidDocument();
        }
    }

    private ApplicationException invalidDocument() {
        return new ApplicationException(ErrorCode.INFRASTRUCTURE_UNAVAILABLE, "会话上下文格式异常，请联系维护人员");
    }

    private String file(String userId, String sessionId, String key) {
        return directory(userId, sessionId) + "/" + segment(key) + ".txt";
    }

    private String directory(String userId, String sessionId) {
        return userDirectory(userId) + "/" + segment(sessionId);
    }

    /** 用用户编号的摘要定位目录，避免储存路径直接带上业务用户编号。 */
    private String userDirectory(String userId) {
        return client.root() + "/" + (userId == null ? "_anonymous" : sha256(userId));
    }

    /** 会话 ID 和状态 key 各占一级，校验后再拼进文件路径。 */
    private static String segment(String value) {
        if (!OpenVikingClient.isPathSegment(value)) {
            throw new IllegalArgumentException("会话或状态标识格式不正确");
        }
        return value;
    }

    private static String sha256(String content) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Java 运行环境缺少 SHA-256", failure);
        }
    }

    private record Document(long version, String payload) {}
}
