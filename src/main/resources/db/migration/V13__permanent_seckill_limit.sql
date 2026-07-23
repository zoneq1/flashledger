-- W6-F：秒杀券改为永久一人一单，普通券不再限制同一用户下单次数
-- 说明：
--   1. buyer_key 只在秒杀订单落库时写入 user_id:voucher_id，取消/超时/退款都不清空；
--   2. 普通券 buyer_key 为 NULL，MySQL 唯一索引允许多个 NULL，因此普通券可重复下单；
--   3. 回填历史秒杀订单时，同一用户同一张券只保留最早一笔的 buyer_key，历史重复单保持 NULL。
ALTER TABLE tb_voucher_order
    DROP INDEX uk_active_user_voucher,
    DROP COLUMN active_key,
    ADD COLUMN buyer_key VARCHAR(64) NULL COMMENT '秒杀券永久限购键（user_id:voucher_id），普通券为 NULL'
        AFTER user_id;

CREATE TEMPORARY TABLE tmp_seckill_keep AS
SELECT MIN(o.id) AS id
FROM tb_voucher_order o
         JOIN tb_voucher v ON v.id = o.voucher_id
WHERE v.type = 1
GROUP BY o.user_id, o.voucher_id;

UPDATE tb_voucher_order o
    JOIN tmp_seckill_keep k ON k.id = o.id
SET o.buyer_key = CONCAT(o.user_id, ':', o.voucher_id);

DROP TEMPORARY TABLE tmp_seckill_keep;

ALTER TABLE tb_voucher_order
    ADD UNIQUE KEY uk_seckill_buyer (buyer_key);
