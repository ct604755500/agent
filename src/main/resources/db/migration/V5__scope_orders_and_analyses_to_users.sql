-- 历史记录没有可信的用户归属。业务方完成归属核对前，用户接口不读取这些记录。
ALTER TABLE complaint_order_snapshot ADD COLUMN user_id VARCHAR(128);
ALTER TABLE complaint_analysis ADD COLUMN user_id VARCHAR(128);
ALTER TABLE complaint_analysis ADD COLUMN order_status VARCHAR(24)
    CHECK (order_status IN ('PROCESSING', 'SHIPPED', 'DELIVERED', 'CANCELLED'));

ALTER TABLE complaint_analysis ADD CONSTRAINT ck_verified_order_owner
    CHECK (order_status IS NULL OR (order_number IS NOT NULL AND user_id IS NOT NULL));
