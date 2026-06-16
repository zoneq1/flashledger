-- W2-A 演示数据：店铺、券、秒杀库存、演示用户
-- ID 与前端 mock 对齐，方便后续把 USE_MOCK 切到 false

INSERT INTO `tb_user` (`id`, `phone`, `password`, `nick_name`, `icon`) VALUES
    (1, '13800000000', '', '演示用户', '');

INSERT INTO `tb_shop`
    (`id`, `name`, `type_id`, `images`, `area`, `address`, `x`, `y`, `avg_price`, `sold`, `comments`, `score`, `open_hours`)
VALUES
    (1, '西溪湿地·摇橹船', 1, 'cover-1', '西湖区', '杭州市西湖区西溪湿地周家村', 120.068, 30.268, 128.00, 163, 128, 48, '08:00-17:30'),
    (2, '西湖夜游·画舫', 1, 'cover-2', '上城区', '杭州市上城区湖滨路', 120.162, 30.253, 88.00, 236, 96, 49, '18:00-21:30');

INSERT INTO `tb_voucher`
    (`id`, `shop_id`, `title`, `sub_title`, `rules`, `pay_value`, `actual_value`, `type`, `status`, `begin_time`, `end_time`)
VALUES
    (1, 1, '西溪湿地摇橹船双人票', '含船票 2 张，周末通用，需提前 2 小时预约',
     '每单限购 1 张；未使用可在有效期内申请退款，核销后不可退。', 128.00, 180.00, 1, 1,
     DATE_SUB(NOW(3), INTERVAL 2 HOUR), DATE_ADD(NOW(3), INTERVAL 3 HOUR)),
    (2, 1, '宋城千古情贵宾席（19:00 场）', '含演出票 1 张，需在开场前 30 分钟取票',
     '演出票一经预订不可改签；未取票可在开场前 2 小时申请退款。', 320.00, 380.00, 1, 1,
     DATE_SUB(NOW(3), INTERVAL 30 MINUTE), DATE_ADD(NOW(3), INTERVAL 5 HOUR)),
    (3, 2, '西湖夜游船票·含讲解', '19:30 班次，含 40 分钟湖上讲解与茶点',
     '雨天正常发船；恶劣天气停航可全额退款。', 88.00, 120.00, 1, 1,
     DATE_SUB(NOW(3), INTERVAL 4 HOUR), DATE_ADD(NOW(3), INTERVAL 2 HOUR)),
    (4, 2, '灵隐飞来峰联票', '灵隐寺 + 飞来峰景区联票，当日有效',
     '联票需在景区入口核销；核销后不支持退款。', 45.00, 75.00, 1, 1,
     DATE_SUB(NOW(3), INTERVAL 3 HOUR), DATE_ADD(NOW(3), INTERVAL 8 HOUR));

INSERT INTO `tb_seckill_voucher`
    (`voucher_id`, `stock`, `init_stock`, `sold`, `begin_time`, `end_time`)
VALUES
    (1, 37, 200, 163, DATE_SUB(NOW(3), INTERVAL 2 HOUR), DATE_ADD(NOW(3), INTERVAL 3 HOUR)),
    (2, 12, 100, 88, DATE_SUB(NOW(3), INTERVAL 30 MINUTE), DATE_ADD(NOW(3), INTERVAL 5 HOUR)),
    (3, 64, 300, 236, DATE_SUB(NOW(3), INTERVAL 4 HOUR), DATE_ADD(NOW(3), INTERVAL 2 HOUR)),
    (4, 9, 150, 141, DATE_SUB(NOW(3), INTERVAL 3 HOUR), DATE_ADD(NOW(3), INTERVAL 8 HOUR));