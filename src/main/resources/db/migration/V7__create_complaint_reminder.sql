-- 草稿和确认结果保存在同一行。只有提交后的记录才有对外催办编号。
CREATE TABLE complaint_reminder (
    draft_id UUID PRIMARY KEY,
    user_id VARCHAR(128) NOT NULL,
    session_id VARCHAR(36) NOT NULL,
    complaint_id VARCHAR(64) NOT NULL,
    content TEXT NOT NULL CHECK (char_length(content) BETWEEN 1 AND 8000),
    status VARCHAR(16) NOT NULL CHECK (status IN ('DRAFT', 'SUBMITTED', 'CANCELLED')),
    reminder_id UUID UNIQUE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decided_at TIMESTAMP WITH TIME ZONE,
    CHECK ((status = 'SUBMITTED') = (reminder_id IS NOT NULL)),
    CHECK ((status <> 'DRAFT') = (decided_at IS NOT NULL))
);
