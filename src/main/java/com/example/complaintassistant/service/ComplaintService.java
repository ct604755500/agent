package com.example.complaintassistant.service;

import com.example.complaintassistant.common.error.ApplicationException;
import com.example.complaintassistant.common.error.ErrorCode;
import com.example.complaintassistant.domain.model.ComplaintReminder;
import com.example.complaintassistant.domain.model.ComplaintReminder.Decision;
import com.example.complaintassistant.domain.model.ComplaintReminder.Status;
import com.example.complaintassistant.domain.model.ComplaintStatus;
import com.example.complaintassistant.domain.model.ReminderProposal;
import com.example.complaintassistant.infrastructure.persistence.mapper.ComplaintReminderMapper;
import com.example.complaintassistant.infrastructure.persistence.mapper.ComplaintStatusMapper;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** 处理投诉单查询、催办规则校验和用户决定。 */
@Service
@RequiredArgsConstructor
public class ComplaintService {
    /** 工单仍在受理或处理时可催办。 */
    private static final Set<String> REMINDABLE_STATUSES = Set.of("RECEIVED", "PROCESSING");

    /** 与催办正文的数据库长度约定一致。 */
    private static final int MAX_CONTENT_LENGTH = 8000;

    private final ComplaintStatusMapper complaintMapper;
    private final ComplaintReminderMapper reminderMapper;

    /** 只查询属于当前用户的工单，查不到时返回 null。 */
    public ComplaintStatus findOwned(String userId, String complaintId) {
        return complaintMapper.findOwned(userId, complaintId);
    }

    /** 核验模型拟定的催办内容和目标，供本轮准备草稿。 */
    public ReminderProposal prepareReminder(String userId, String complaintId, String content) {
        if (content == null || content.isBlank() || content.indexOf('\0') >= 0) {
            throw new ApplicationException(ErrorCode.INVALID_REQUEST, "请提供有效的催办内容");
        }
        String text = content.strip();
        if (text.codePointCount(0, text.length()) > MAX_CONTENT_LENGTH) {
            throw new ApplicationException(ErrorCode.INVALID_REQUEST, "催办内容不能超过 8000 字");
        }
        checkReminderEligibility(findOwned(userId, complaintId));
        return new ReminderProposal(complaintId, text);
    }

    /** Agent 返回本轮结果后，保存供该用户在本会话中确认的草稿。 */
    public ComplaintReminder saveReminderDraft(
            String userId, String sessionId, ReminderProposal proposal) {
        ComplaintReminder draft = ComplaintReminder.draft(UUID.randomUUID().toString(), proposal);
        reminderMapper.insertDraft(userId, sessionId, draft);
        return draft;
    }

    /** 读取会话中已保存的草稿和决定结果，页面刷新后仍可审阅。 */
    public List<ComplaintReminder> findSessionReminders(String userId, String sessionId) {
        return reminderMapper.findSessionReminders(userId, sessionId);
    }

    /** 确认或取消指定草稿。重试同一个决定时返回已保存的结果。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ComplaintReminder decideReminder(
            String userId, String sessionId, String draftId, Decision decision) {
        ComplaintReminder draft = reminderMapper.findOwnedForUpdate(userId, sessionId, draftId);
        if (draft == null) {
            throw new ApplicationException(ErrorCode.REMINDER_DRAFT_NOT_FOUND, "催办草稿不存在");
        }
        Status targetStatus =
                switch (decision) {
                    case CONFIRM -> Status.SUBMITTED;
                    case CANCEL -> Status.CANCELLED;
                };
        if (draft.status() == targetStatus) {
            return draft;
        }
        if (draft.status() != Status.DRAFT) {
            throw new ApplicationException(ErrorCode.REMINDER_ALREADY_DECIDED, "催办草稿已有处理结果");
        }

        String reminderId = null;
        if (decision == Decision.CONFIRM) {
            checkReminderEligibility(
                    complaintMapper.findOwnedForShare(userId, draft.complaintId()));
            reminderId = UUID.randomUUID().toString();
        }
        return reminderMapper.decide(draft.draftId(), targetStatus, reminderId);
    }

    /** 工单归属和可催办状态由业务数据判定。 */
    private static void checkReminderEligibility(ComplaintStatus complaint) {
        if (complaint == null) {
            throw new ApplicationException(ErrorCode.COMPLAINT_NOT_FOUND, "未查到该工单");
        }
        if (!REMINDABLE_STATUSES.contains(complaint.status())) {
            throw new ApplicationException(ErrorCode.REMINDER_NOT_ALLOWED, "工单已处理或已关闭，无法催办");
        }
    }
}
