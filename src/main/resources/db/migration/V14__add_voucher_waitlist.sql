-- FlashLedger W6-G 秒杀候补队列
-- 约定同 V1：utf8mb4_0900_ai_ci、InnoDB、DATETIME(3)、BIGINT UNSIGNED、无物理外键
-- 状态：0 候补中，1 已递补，2 已取消，3 已过期
CREATE TABLE `tb_voucher_waitlist` (
  `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `voucher_id`  BIGINT UNSIGNED NOT NULL COMMENT '秒杀券 id',
  `user_id`     BIGINT UNSIGNED NOT NULL COMMENT '候补用户 id',
  `status`      TINYINT         NOT NULL DEFAULT 0 COMMENT '0 候补中，1 已递补，2 已取消，3 已过期',
  `order_id`    BIGINT UNSIGNED DEFAULT NULL COMMENT '递补生成的订单 id',
  `create_time` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '入队时间',
  `update_time` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_voucher_user` (`voucher_id`, `user_id`),
  KEY `idx_status_create` (`status`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '秒杀候补队列';
