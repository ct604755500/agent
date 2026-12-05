-- 用于开发联调。先运行 Flyway 建表，再执行此文件。
INSERT INTO complaint_ticket_snapshot
    (complaint_id, user_id, status, department, last_update_time)
VALUES
    ('C1001', 'customer-1', 'PROCESSING', '售后服务部', '2026-12-01T10:00:00+08:00'),
    ('C1002', 'customer-1', 'RESOLVED', '安装服务部', '2026-12-02T14:30:00+08:00'),
    ('C1003', 'customer-2', 'RECEIVED', '客服受理部', '2026-12-03T09:15:00+08:00'),
    ('C1004', 'customer-2', 'CLOSED', '售后服务部', '2026-12-03T16:40:00+08:00')
ON CONFLICT (complaint_id) DO NOTHING;
