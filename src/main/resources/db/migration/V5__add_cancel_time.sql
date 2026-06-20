-- W2-F：订单取消时间，用于超时取消审计
ALTER TABLE tb_voucher_order
    ADD COLUMN cancel_time DATETIME(3) NULL COMMENT '取消时间' AFTER refund_time;