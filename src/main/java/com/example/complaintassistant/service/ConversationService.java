package com.example.complaintassistant.service;

import com.example.complaintassistant.domain.model.ComplaintReminder;
import com.example.complaintassistant.domain.model.ComplaintStatus;
import com.example.complaintassistant.domain.model.ConversationContextHit;
import com.example.complaintassistant.domain.model.PolicyEvidence;
import java.util.List;
import reactor.core.publisher.Flux;

/** 投诉会话服务。 */
public interface ConversationService {
    /** reply 是模型答复。业务事实来自工具，reminder 是本轮保存的待确认草稿。 */
    record Reply(
            String sessionId,
            String reply,
            ComplaintStatus complaint,
            PolicyEvidence policyEvidence,
            ComplaintReminder reminder) {}

    /** 发送一条消息。sessionId 为 null 时创建会话，后续使用响应里的 ID。 */
    Reply send(String userId, String sessionId, String content);

    /** 可交给前端按类型展示的业务数据。 */
    record Card(String type, Object data) {}

    /** 将当前输入交给 Agent，逐条返回可公开的 SDK 事件 JSON。 */
    Flux<String> stream(String userId, String sessionId, String content, String traceId);

    /** 已保存的公开消息。 */
    record HistoryMessage(String id, String role, String text) {}

    /** 当前会话可恢复的消息和业务卡片。 */
    record History(String sessionId, List<HistoryMessage> messages, List<Card> cards) {}

    /** 读取本人会话的已保存消息和持久化业务结果。 */
    History history(String userId, String sessionId);

    /** 在本用户的指定会话中查找包含关键词的历史原话。 */
    List<ConversationContextHit> searchContext(String userId, String sessionId, String keyword);
}
