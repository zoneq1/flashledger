-- FlashLedger W4-C 商户日结单
-- 约定同 V1：utf8mb4_0900_ai_ci、InnoDB、DATETIME(3)、BIGINT UNSIGNED、金额 DECIMAL(10,2) 元、无物理外键

CREATE TABLE `tb_settlement_daily` (
  `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `shop_id`       BIGINT UNSIGNED NOT NULL COMMENT '商户 id',
  `stat_date`     DATE            NOT NULL COMMENT '统计日期（按 use_time / refund_time 归属日）',
  `order_count`   INT             NOT NULL DEFAULT 0 COMMENT '当日核销笔数',
  `used_amount`   DECIMAL(10,2)   NOT NULL DEFAULT 0 COMMENT '已核销金额（元）',
  `refund_amount` DECIMAL(10,2)   NOT NULL DEFAULT 0 COMMENT '当日退款金额（元）',
  `net_amount`    DECIMAL(10,2)   NOT NULL DEFAULT 0 COMMENT '应结算 = used - refund（元）',
  `status`        TINYINT         NOT NULL DEFAULT 0 COMMENT '0 草稿，1 已确认',
  `create_time`   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_shop_date` (`shop_id`, `stat_date`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '商户日结单';
