-- FlashLedger W7-A 商户钱包与提现
-- 约定同 V1：utf8mb4_0900_ai_ci、InnoDB、DATETIME(3)、BIGINT UNSIGNED、金额 DECIMAL(10,2) 元、无物理外键
-- 钱包按店铺一店一账：可用余额 + 提现冻结余额；日结单确认时把商户应结计入可用余额
CREATE TABLE `tb_merchant_wallet` (
  `shop_id`            BIGINT UNSIGNED NOT NULL COMMENT '店铺 id，一店一钱包',
  `available_balance`  DECIMAL(10,2)   NOT NULL DEFAULT 0.00 COMMENT '可用余额（元），允许为负',
  `frozen_balance`     DECIMAL(10,2)   NOT NULL DEFAULT 0.00 COMMENT '提现冻结余额（元）',
  `total_withdrawn`    DECIMAL(10,2)   NOT NULL DEFAULT 0.00 COMMENT '累计已打款提现金额（元）',
  `create_time`        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `update_time`        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  PRIMARY KEY (`shop_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '商户钱包账户';

CREATE TABLE `tb_wallet_ledger` (
  `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `shop_id`        BIGINT UNSIGNED NOT NULL COMMENT '店铺 id',
  `biz_type`       VARCHAR(32)     NOT NULL COMMENT 'SETTLEMENT 日结入账 / WITHDRAWAL_PAID 提现打款',
  `biz_id`         VARCHAR(64)     NOT NULL COMMENT '业务幂等键（日结单 id 或提现单 id）',
  `amount`         DECIMAL(10,2)   NOT NULL COMMENT '资金变动金额，正为入账，负为打款出账',
  `balance_after`  DECIMAL(10,2)   NOT NULL COMMENT '变动后总余额（可用 + 冻结）',
  `remark`         VARCHAR(255)    DEFAULT NULL COMMENT '备注',
  `create_time`    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '发生时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wallet_biz` (`shop_id`, `biz_type`, `biz_id`),
  KEY `idx_shop_created` (`shop_id`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '商户钱包资金流水';

CREATE TABLE `tb_withdrawal` (
  `id`               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `shop_id`          BIGINT UNSIGNED NOT NULL COMMENT '店铺 id',
  `merchant_user_id` BIGINT UNSIGNED NOT NULL COMMENT '申请商户账号 id',
  `amount`           DECIMAL(10,2)   NOT NULL COMMENT '提现金额（元）',
  `status`           TINYINT         NOT NULL DEFAULT 0 COMMENT '0 待审核，1 已打款，2 已驳回',
  `apply_time`       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '申请时间',
  `audit_time`       DATETIME(3)     DEFAULT NULL COMMENT '审核时间',
  `auditor_id`       BIGINT UNSIGNED DEFAULT NULL COMMENT '审核管理员 id',
  `reject_reason`    VARCHAR(255)    DEFAULT NULL COMMENT '驳回原因',
  PRIMARY KEY (`id`),
  KEY `idx_shop_status` (`shop_id`, `status`),
  KEY `idx_status_apply` (`status`, `apply_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '商户提现申请单';
