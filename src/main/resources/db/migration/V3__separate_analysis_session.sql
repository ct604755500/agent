-- 当前分析表为空。每段对话中的轮次唯一；并发写入相同轮次时只接受其中一条。
ALTER TABLE complaint_analysis ADD COLUMN session_id VARCHAR(36) NOT NULL;
ALTER TABLE complaint_analysis ADD COLUMN turn_number BIGINT NOT NULL CHECK (turn_number > 0);
ALTER TABLE complaint_analysis ADD CONSTRAINT uq_complaint_analysis_turn UNIQUE(session_id, turn_number);
