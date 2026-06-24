-- W2-J：普通券（type=0）库存与演示数据
-- 秒杀券继续使用 tb_seckill_voucher，普通券使用 tb_voucher.stock/sold，二者不双写。
ALTER TABLE tb_voucher
    ADD COLUMN stock INT NOT NULL DEFAULT 0 COMMENT '普通券剩余库存',
    ADD COLUMN sold INT NOT NULL DEFAULT 0 COMMENT '普通券已售';

INSERT INTO tb_voucher
    (`id`, `shop_id`, `title`, `sub_title`, `rules`, `pay_value`, `actual_value`,
     `type`, `status`, `stock`, `sold`, `begin_time`, `end_time`)
VALUES
    (5, 1, '西溪湿地手作体验券', '含手作材料与指导，随到随用',
     '每单限购 1 张；未使用可在有效期内申请退款。', 68.00, 98.00, 0, 1, 100, 12,
     DATE_SUB(NOW(3), INTERVAL 1 DAY), DATE_ADD(NOW(3), INTERVAL 30 DAY)),
    (6, 1, '宋城汉服租赁券', '含基础妆造，需提前预约',
     '租赁时长 4 小时；超时按门店标准补差。', 99.00, 158.00, 0, 1, 60, 8,
     DATE_SUB(NOW(3), INTERVAL 1 DAY), DATE_ADD(NOW(3), INTERVAL 30 DAY)),
    (7, 2, '西湖茶点双人券', '含茶点与 40 分钟湖景位',
     '需提前 2 小时预约；节假日通用。', 58.00, 88.00, 0, 1, 80, 20,
     DATE_SUB(NOW(3), INTERVAL 1 DAY), DATE_ADD(NOW(3), INTERVAL 30 DAY));