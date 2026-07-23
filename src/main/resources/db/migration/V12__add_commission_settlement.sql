-- FlashLedger 平台抽佣与商户应结结算
-- 约定同 V1：utf8mb4_0900_ai_ci、InnoDB、DATETIME(3)、BIGINT UNSIGNED、金额 DECIMAL(10,2) 元、无物理外键

ALTER TABLE `tb_shop`
  ADD COLUMN `commission_rate` DECIMAL(5,4) NOT NULL DEFAULT 0.0500 COMMENT '平台佣金率（0~1）' AFTER `avg_price`;

ALTER TABLE `tb_settlement_daily`
  ADD COLUMN `commission_rate` DECIMAL(5,4) NOT NULL DEFAULT 0.0500 COMMENT '结算时店铺佣金率快照' AFTER `net_amount`,
  ADD COLUMN `platform_fee` DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '平台服务费（元），负净额时为负' AFTER `commission_rate`,
  ADD COLUMN `merchant_amount` DECIMAL(10,2) NOT NULL DEFAULT 0.00 COMMENT '商户应结（元）= net - platform_fee' AFTER `platform_fee`;

-- 历史日结单按默认佣金率 0.0500 回填平台服务费与商户应结
UPDATE `tb_settlement_daily`
SET `platform_fee` = ROUND(`net_amount` * `commission_rate`, 2),
    `merchant_amount` = `net_amount` - ROUND(`net_amount` * `commission_rate`, 2)
WHERE `net_amount` <> 0;
