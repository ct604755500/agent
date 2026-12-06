package com.example.complaintassistant.service;

import com.example.complaintassistant.common.error.ApplicationException;
import com.example.complaintassistant.common.error.ErrorCode;
import com.example.complaintassistant.domain.model.ComplaintFollowUp;
import com.example.complaintassistant.domain.model.ComplaintFollowUp.Action;
import com.example.complaintassistant.domain.model.ComplaintFollowUp.LatestReminder;
import com.example.complaintassistant.domain.model.ComplaintFollowUp.Stage;
import com.example.complaintassistant.domain.model.ComplaintReminder;
import com.example.complaintassistant.domain.model.ComplaintReminder.Decision;
import com.example.complaintassistant.domain.model.ComplaintReminder.Status;
import com.example.complaintassistant.domain.model.ComplaintStatus;
import com.example.complaintassistant.domain.model.ReminderProposal;
import com.example.complaintassistant.infrastructure.ontology.ComplaintOntology;
import com.example.complaintassistant.infrastructure.persistence.mapper.ComplaintReminderMapper;
import com.example.complaintassistant.infrastructure.persistence.mapper.ComplaintStatusMapper;
import java.util.ArrayList;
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
    private final ComplaintOntology ontology;

    /** 只查询属于当前用户的工单，查不到时返回 null。 */
    public ComplaintStatus findOwned(String userId, String complaintId) {
        return complaintMapper.findOwned(userId, complaintId);
    }

    /**
     * 根据同一个数据库快照中的工单和催办记录，整理用户可以选择的操作。
     *
     * @return 未查到本人名下的工单时返回 null
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ComplaintFollowUp assessFollowUp(String userId, String complaintId) {
        ComplaintStatus complaint = findOwned(userId, complaintId);
        if (complaint == null) {
            return null;
        }

        Stage stage = ontology.stageOf(complaint.status());
        // 本体给出业务阶段。能否催办还要以 Java 中的业务规则为准。
        boolean reminderAllowed = isReminderAllowed(complaint, stage);
        LatestReminder latest = reminderMapper.findLatestActive(userId, complaintId);
        List<Action> actions = new ArrayList<>();
        if (latest != null && latest.status() == Status.SUBMITTED) {
            actions.add(Action.CHECK_PREVIOUS_REMINDER);
        } else if (reminderAllowed) {
            // 已有草稿时优先找回原草稿，避免一句“怎么办”就建议重复催办。
            actions.add(latest == null ? Action.PREPARE_REMINDER : Action.REVIEW_EXISTING_DRAFT);
        }
        actions.add(Action.SEARCH_POLICY);
        return new ComplaintFollowUp(complaint, stage, reminderAllowed, latest, actions);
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

    /** 工单归属和可催办状态由业务数据判定，准备和确认时都要查最新状态。 */
    private void checkReminderEligibility(ComplaintStatus complaint) {
        if (complaint == null) {
            throw new ApplicationException(ErrorCode.COMPLAINT_NOT_FOUND, "未查到该工单");
        }
        if (!isReminderAllowed(complaint, ontology.stageOf(complaint.status()))) {
            throw new ApplicationException(ErrorCode.REMINDER_NOT_ALLOWED, "工单当前状态不允许催办");
        }
    }

    private static boolean isReminderAllowed(ComplaintStatus complaint, Stage stage) {
        return stage == Stage.ACTIVE && REMINDABLE_STATUSES.contains(complaint.status());
    }
}
