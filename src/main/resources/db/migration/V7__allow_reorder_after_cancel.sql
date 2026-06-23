-- W2-I：放开“一人一单”为“一人同时一单”
-- 取消（4）/退款（6）后释放资格，允许同一用户对同一张券重新抢购。
-- 历史订单保留，旧 uk_user_voucher 改为仅对活跃订单生效的生成列唯一索引。
ALTER TABLE tb_voucher_order
    DROP INDEX uk_user_voucher,
    ADD COLUMN active_key VARCHAR(64)
        GENERATED ALWAYS AS (
            CASE WHEN status IN (1, 2, 3, 5)
                 THEN CONCAT(user_id, ':', voucher_id)
                 ELSE NULL END
        ) STORED COMMENT '活跃订单唯一键；取消/退款后为 NULL',
    ADD UNIQUE KEY uk_active_user_voucher (active_key),
    ADD KEY idx_user_status_create (user_id, status, create_time);