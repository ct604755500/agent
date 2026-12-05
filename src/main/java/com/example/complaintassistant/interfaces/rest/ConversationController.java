package com.example.complaintassistant.interfaces.rest;

import com.example.complaintassistant.common.web.ApiResponse;
import com.example.complaintassistant.domain.model.ComplaintReminder;
import com.example.complaintassistant.domain.model.ComplaintReminder.Decision;
import com.example.complaintassistant.domain.model.ConversationContextHit;
import com.example.complaintassistant.service.ComplaintService;
import com.example.complaintassistant.service.ConversationService;
import com.example.complaintassistant.service.ConversationService.History;
import com.example.complaintassistant.service.ConversationService.Reply;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/** 接收会话消息、历史搜索和会话中催办草稿的决定。 */
@RestController
@RequestMapping("/api/v1/complaint-assistant")
@RequiredArgsConstructor
public class ConversationController {
    private final ConversationService conversations;
    private final ComplaintService complaints;

    private static final String SESSION_ID_FORMAT =
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final String USER_ID_FORMAT = "[A-Za-z0-9][A-Za-z0-9._-]{0,127}";

    /** 首轮省略 sessionId，后续传服务返回的 ID。 */
    public record MessageRequest(
            @NotBlank @Size(max = 8000) String content,
            @Pattern(regexp = SESSION_ID_FORMAT) String sessionId) {
        public MessageRequest {
            if (content != null && content.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("消息不能包含空字符");
            }
            // 发消息时把客户端传回的 UUID 统一成小写，避免同一个会话出现两种存储键。
            if (sessionId != null) sessionId = sessionId.strip().toLowerCase(Locale.ROOT);
        }
    }

    /** 接收一条消息并返回本轮答复。X-User-Id 是本地联调用的用户编号。 */
    @PostMapping(value = "/messages", produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<Reply> send(
            @RequestHeader("X-User-Id") @Pattern(regexp = USER_ID_FORMAT) String userId,
            @Valid @RequestBody MessageRequest request) {
        return ApiResponse.success(
                conversations.send(userId, request.sessionId(), request.content()));
    }

    /** 每项是一个 SDK 事件的公开 JSON，Spring 将它写成独立的 SSE data 帧。 */
    @PostMapping(value = "/messages/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<String> stream(
            @RequestHeader("X-User-Id") @Pattern(regexp = USER_ID_FORMAT) String userId,
            @Valid @RequestBody MessageRequest request,
            HttpServletResponse response) {
        response.setHeader("X-Accel-Buffering", "no");
        // 无输出时发送空 data 帧，Servlet 可通过写入失败发现客户端已断开。
        return conversations.stream(
                        userId, request.sessionId(), request.content(), MDC.get("traceId"))
                .publish(
                        events ->
                                Flux.merge(
                                        events,
                                        Flux.interval(Duration.ofSeconds(5))
                                                .onBackpressureDrop()
                                                .map(ignored -> "")
                                                .takeUntilOther(events.ignoreElements())));
    }

    /** 浏览器重新打开已有会话时读取已保存的对话。 */
    @GetMapping(
            value = "/sessions/{sessionId}/history",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<History>> history(
            @RequestHeader("X-User-Id") @Pattern(regexp = USER_ID_FORMAT) String userId,
            @PathVariable @Pattern(regexp = SESSION_ID_FORMAT) String sessionId) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(conversations.history(userId, sessionId)));
    }

    /** 用户只能决定是否提交已审阅的草稿。目标和正文由草稿提供。 */
    public record ReminderDecisionRequest(@NotNull Decision decision) {}

    /** 确认或取消当前用户、本会话的催办草稿。 */
    @PostMapping(
            value = "/sessions/{sessionId}/reminders/{draftId}/decision",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<ComplaintReminder> decideReminder(
            @RequestHeader("X-User-Id") @Pattern(regexp = USER_ID_FORMAT) String userId,
            @PathVariable @Pattern(regexp = SESSION_ID_FORMAT) String sessionId,
            @PathVariable UUID draftId,
            @Valid @RequestBody ReminderDecisionRequest request) {
        return ApiResponse.success(
                complaints.decideReminder(
                        userId, sessionId, draftId.toString(), request.decision()));
    }

    /** 搜索词限制在一行内，方便用户按原样查找。 */
    public record ContextSearchRequest(
            @NotBlank @Size(max = 100) @Pattern(regexp = "[^\\p{Cntrl}\\x{2028}\\x{2029}]*")
                    String keyword) {}

    /** 查找指定会话里用户说过的话，用户和会话的归属由服务层读取时判断。 */
    @PostMapping(
            value = "/sessions/{sessionId}/context/search",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<List<ConversationContextHit>> searchContext(
            @RequestHeader("X-User-Id") @Pattern(regexp = USER_ID_FORMAT) String userId,
            @PathVariable @Pattern(regexp = SESSION_ID_FORMAT) String sessionId,
            @Valid @RequestBody ContextSearchRequest request) {
        return ApiResponse.success(
                conversations.searchContext(userId, sessionId, request.keyword()));
    }
}
