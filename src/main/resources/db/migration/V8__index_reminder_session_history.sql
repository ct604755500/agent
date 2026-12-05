CREATE INDEX idx_complaint_reminder_session_history
    ON complaint_reminder (user_id, session_id, created_at, draft_id);
