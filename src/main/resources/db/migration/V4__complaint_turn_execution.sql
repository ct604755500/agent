-- 每个会话仅在受理、补充和提交时锁定这一行。模型推理在事务外执行。
CREATE TABLE complaint_session (
    session_id VARCHAR(36) PRIMARY KEY,
    last_turn BIGINT NOT NULL DEFAULT 0,
    checkpoint_id VARCHAR(36),
    active_request_id VARCHAR(36),
    attempt_id VARCHAR(36),
    lease_until TIMESTAMP WITH TIME ZONE,
    CHECK ((active_request_id IS NULL AND attempt_id IS NULL AND lease_until IS NULL)
        OR (active_request_id IS NOT NULL AND attempt_id IS NOT NULL AND lease_until IS NOT NULL))
);
-- V3 的成功历史位于以业务 sessionId 命名的官方 Redis 状态中。
INSERT INTO complaint_session(session_id,last_turn,checkpoint_id)
SELECT session_id, MAX(turn_number), session_id FROM complaint_analysis GROUP BY session_id;

CREATE TABLE complaint_request (
    request_id VARCHAR(36) PRIMARY KEY,
    analysis_id VARCHAR(36) NOT NULL UNIQUE,
    session_id VARCHAR(36) NOT NULL,
    new_session BOOLEAN NOT NULL,
    base_turn BIGINT,
    original_content TEXT NOT NULL,
    original_order VARCHAR(64),
    content TEXT NOT NULL CHECK (char_length(content) BETWEEN 1 AND 8000),
    order_number VARCHAR(64),
    revision BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(12) NOT NULL CHECK (status IN ('RUNNING','FAILED','COMPLETED'))
);
CREATE TABLE complaint_steer (
    analysis_id VARCHAR(36) NOT NULL REFERENCES complaint_request(analysis_id),
    request_id VARCHAR(36) NOT NULL,
    content TEXT NOT NULL,
    order_number VARCHAR(64),
    revision BIGINT NOT NULL,
    PRIMARY KEY (analysis_id, request_id)
);
