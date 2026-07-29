-- FlashLedger 退款失败人工放弃审计
-- 约定同 V1：utf8mb4_0900_ai_ci、InnoDB、DATETIME(3)、BIGINT UNSIGNED、无物理外键
CREATE TABLE `tb_refund_abandon_audit` (
  `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `order_id`        BIGINT UNSIGNED NOT NULL COMMENT '订单 id',
  `refund_id`       BIGINT UNSIGNED NOT NULL COMMENT '退款单 id',
  `operator_id`     BIGINT UNSIGNED NOT NULL COMMENT '操作管理员 id',
  `reason`          VARCHAR(255)    NOT NULL COMMENT '放弃原因',
  `restored_status` TINYINT         NOT NULL COMMENT '放弃后恢复的订单状态：2 已支付 / 3 已核销',
  `create_time`     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '放弃时间',
  PRIMARY KEY (`id`),
  KEY `idx_order_time` (`order_id`, `create_time`),
  KEY `idx_refund` (`refund_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '退款失败人工放弃审计';
