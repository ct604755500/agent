-- 由工单系统同步的只读数据。user_id 是业务认证后的投诉人身份。
CREATE TABLE complaint_ticket_snapshot (
    complaint_id VARCHAR(64) PRIMARY KEY,
    user_id VARCHAR(128) NOT NULL,
    status VARCHAR(24) NOT NULL CHECK (status IN ('RECEIVED', 'PROCESSING', 'RESOLVED', 'CLOSED')),
    department VARCHAR(128) NOT NULL,
    last_update_time TIMESTAMP WITH TIME ZONE NOT NULL
);
