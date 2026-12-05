-- 受信任订单服务同步的最小只读投影；投诉助手只需要订单号和履约状态。
CREATE TABLE complaint_order_snapshot (
    order_number VARCHAR(64) PRIMARY KEY,
    fulfillment_status VARCHAR(24) NOT NULL
        CHECK (fulfillment_status IN ('PROCESSING', 'SHIPPED', 'DELIVERED', 'CANCELLED'))
);

-- 第一阶段的记录以及未绑定订单的分析允许此列为空。未查到订单也是有效查询结果。
ALTER TABLE complaint_analysis ADD COLUMN order_number VARCHAR(64);
