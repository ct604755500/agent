package com.example.complaintassistant.domain.model;

import java.time.OffsetDateTime;

/**
 * 返回给用户的催办草稿或决定结果。
 *
 * @param draftId 草稿编号，确认或取消时使用
 * @param complaintId 草稿绑定的原投诉单号
 * @param content 用户审核的催办正文
 * @param status 当前处理状态
 * @param reminderId 提交后生成的催办编号，草稿和取消时为空
 * @param decidedAt 数据库记录的确认或取消时间，草稿时为空
 */
public record ComplaintReminder(
        String draftId,
        String complaintId,
        String content,
        Status status,
        String reminderId,
        OffsetDateTime decidedAt) {
    /** 草稿只有一次决定，提交和取消均为终态。 */
    public enum Status {
        DRAFT,
        SUBMITTED,
        CANCELLED
    }

    /** 由用户在草稿页面发出的操作。 */
    public enum Decision {
        CONFIRM,
        CANCEL
    }

    /** 创建待确认草稿的响应，催办编号在确认后生成。 */
    public static ComplaintReminder draft(String draftId, ReminderProposal proposal) {
        return new ComplaintReminder(
                draftId, proposal.complaintId(), proposal.content(), Status.DRAFT, null, null);
    }
}
