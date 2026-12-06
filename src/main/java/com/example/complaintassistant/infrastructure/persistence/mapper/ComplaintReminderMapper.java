package com.example.complaintassistant.infrastructure.persistence.mapper;

import com.example.complaintassistant.domain.model.ComplaintFollowUp.LatestReminder;
import com.example.complaintassistant.domain.model.ComplaintReminder;
import com.example.complaintassistant.domain.model.ComplaintReminder.Status;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ComplaintReminderMapper {
    /** 保存用户看到的目标和正文，后续确认沿用这份数据。 */
    @Insert(
            """
        INSERT INTO complaint_reminder
            (draft_id, user_id, session_id, complaint_id, content, status)
        VALUES
            (CAST(#{draft.draftId} AS UUID), #{userId}, #{sessionId},
             #{draft.complaintId}, #{draft.content}, #{draft.status})
        """)
    void insertDraft(
            @Param("userId") String userId,
            @Param("sessionId") String sessionId,
            @Param("draft") ComplaintReminder draft);

    /** 根据请求身份和会话读取可恢复的催办卡片。 */
    @Select(
            """
        SELECT CAST(draft_id AS TEXT) AS draft_id, complaint_id, content, status,
               CAST(reminder_id AS TEXT) AS reminder_id, decided_at
        FROM complaint_reminder
        WHERE user_id = #{userId} AND session_id = #{sessionId}
        ORDER BY created_at, draft_id
        """)
    List<ComplaintReminder> findSessionReminders(
            @Param("userId") String userId, @Param("sessionId") String sessionId);

    /** 按工单查本人最新的有效记录。换会话后也能看到历史进展，已取消的草稿不参与判断。 */
    @Select(
            """
        SELECT status, CAST(reminder_id AS TEXT) AS reminder_id, decided_at
        FROM complaint_reminder
        WHERE user_id = #{userId} AND complaint_id = #{complaintId}
          AND status IN ('DRAFT', 'SUBMITTED')
        ORDER BY created_at DESC, draft_id DESC
        LIMIT 1
        """)
    LatestReminder findLatestActive(
            @Param("userId") String userId, @Param("complaintId") String complaintId);

    /** 在决定事务内锁定一份本人、本会话的草稿，其他请求等待这份草稿的决定提交。 */
    @Select(
            """
        SELECT CAST(draft_id AS TEXT) AS draft_id, complaint_id, content, status,
               CAST(reminder_id AS TEXT) AS reminder_id, decided_at
        FROM complaint_reminder
        WHERE draft_id = CAST(#{draftId} AS UUID)
          AND user_id = #{userId}
          AND session_id = #{sessionId}
        FOR UPDATE
        """)
    ComplaintReminder findOwnedForUpdate(
            @Param("userId") String userId,
            @Param("sessionId") String sessionId,
            @Param("draftId") String draftId);

    /** 写入决定并返回数据库实际保存的结果。调用方已在同一事务内锁定草稿。 */
    @Select(
            value =
                    """
        UPDATE complaint_reminder
        SET status = #{status},
            reminder_id = CAST(#{reminderId} AS UUID),
            decided_at = CURRENT_TIMESTAMP
        WHERE draft_id = CAST(#{draftId} AS UUID)
        RETURNING CAST(draft_id AS TEXT) AS draft_id, complaint_id, content, status,
                  CAST(reminder_id AS TEXT) AS reminder_id, decided_at
        """,
            affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    ComplaintReminder decide(
            @Param("draftId") String draftId,
            @Param("status") Status status,
            @Param("reminderId") String reminderId);
}
