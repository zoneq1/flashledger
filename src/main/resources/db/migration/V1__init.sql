-- FlashLedger W1 初始化脚本
-- 约定：utf8mb4_0900_ai_ci、InnoDB、DATETIME(3)、BIGINT UNSIGNED、金额 DECIMAL(10,2) 元、无物理外键

CREATE TABLE `tb_user` (
  `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `phone`       VARCHAR(11)     NOT NULL COMMENT '手机号码',
  `password`    VARCHAR(128)    NOT NULL DEFAULT '' COMMENT '密码，加密存储',
  `nick_name`   VARCHAR(32)     NOT NULL DEFAULT '' COMMENT '昵称',
  `icon`        VARCHAR(255)    NOT NULL DEFAULT '' COMMENT '头像',
  `create_time` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `update_time` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_phone` (`phone`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '用户';

CREATE TABLE `tb_shop` (
  `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `name`        VARCHAR(128)    NOT NULL COMMENT '商铺名称',
  `type_id`     BIGINT UNSIGNED NOT NULL COMMENT '商铺类型 id',
  `images`      VARCHAR(1024)   NOT NULL COMMENT '商铺图片，多个图片以逗号隔开',
  `area`        VARCHAR(128)    DEFAULT NULL COMMENT '商圈',
  `address`     VARCHAR(255)    NOT NULL COMMENT '地址',
  `x`           DOUBLE          NOT NULL COMMENT '经度',
  `y`           DOUBLE          NOT NULL COMMENT '纬度',
  `avg_price`   DECIMAL(10,2)   DEFAULT NULL COMMENT '均价（元）',
  `sold`        INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '销量',
  `comments`    INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '评论数量',
  `score`       TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '评分，1~5 分乘 10 保存',
  `open_hours`  VARCHAR(32)     DEFAULT NULL COMMENT '营业时间',
  `create_time` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `update_time` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_type_id` (`type_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '商铺';

CREATE TABLE `tb_voucher` (
  `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `shop_id`       BIGINT UNSIGNED DEFAULT NULL COMMENT '商铺 id',
  `title`         VARCHAR(255)    NOT NULL COMMENT '代金券标题',
  `sub_title`     VARCHAR(255)    DEFAULT NULL COMMENT '副标题',
  `rules`         VARCHAR(1024)   DEFAULT NULL COMMENT '使用规则',
  `pay_value`     DECIMAL(10,2)   NOT NULL COMMENT '支付金额（元）',
  `actual_value`  DECIMAL(10,2)   NOT NULL COMMENT '抵扣金额（元）',
  `type`          TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '0 普通券，1 秒杀券',
  `status`        TINYINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '1 上架，2 下架，3 过期',
  `begin_time`    DATETIME(3)     NOT NULL COMMENT '券生效时间',
  `end_time`      DATETIME(3)     NOT NULL COMMENT '券失效时间',
  `create_time`   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `update_time`   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_shop_status` (`shop_id`, `status`),
  KEY `idx_end_time` (`end_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '代金券';

CREATE TABLE `tb_seckill_voucher` (
  `voucher_id`  BIGINT UNSIGNED NOT NULL COMMENT '关联的优惠券 id',
  `stock`       INT             NOT NULL COMMENT '剩余库存',
  `init_stock`  INT             NOT NULL DEFAULT 0 COMMENT '活动初始库存，对账基准',
  `sold`        INT             NOT NULL DEFAULT 0 COMMENT 'DB 侧占库存订单数：落库 +1，退款成功 -1',
  `begin_time`  DATETIME(3)     NOT NULL COMMENT '秒杀开始时间',
  `end_time`    DATETIME(3)     NOT NULL COMMENT '秒杀结束时间',
  `create_time` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `update_time` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  PRIMARY KEY (`voucher_id`),
  KEY `idx_end_time` (`end_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '秒杀优惠券，与优惠券一对一';

CREATE TABLE `tb_voucher_order` (
  `id`           BIGINT UNSIGNED NOT NULL COMMENT '订单号，由 RedisIdWorker 生成',
  `user_id`      BIGINT UNSIGNED NOT NULL COMMENT '下单用户 id',
  `voucher_id`   BIGINT UNSIGNED NOT NULL COMMENT '购买的代金券 id',
  `amount`       DECIMAL(10,2)   NOT NULL COMMENT '支付金额快照（元）',
  `pay_type`     TINYINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '支付方式 1 余额，2 支付宝，3 微信',
  `status`       TINYINT         NOT NULL DEFAULT 1 COMMENT '1 未支付，2 已支付，3 已核销，4 已取消，5 退款中，6 已退款',
  `verify_code`  VARCHAR(32)     DEFAULT NULL COMMENT '核销券码，全局唯一',
  `request_id`   VARCHAR(64)     DEFAULT NULL COMMENT '客户端幂等键',
  `create_time`  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '下单时间',
  `pay_time`     DATETIME(3)     DEFAULT NULL COMMENT '支付时间',
  `use_time`     DATETIME(3)     DEFAULT NULL COMMENT '核销时间',
  `refund_time`  DATETIME(3)     DEFAULT NULL COMMENT '退款时间',
  `update_time`  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_request_id` (`request_id`),
  UNIQUE KEY `uk_user_voucher` (`user_id`, `voucher_id`),
  UNIQUE KEY `uk_verify_code` (`verify_code`),
  KEY `idx_status_create` (`status`, `create_time`),
  KEY `idx_voucher_status` (`voucher_id`, `status`),
  KEY `idx_use_time` (`use_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '券订单，履约核心事实表';

CREATE TABLE `tb_refund_order` (
  `id`              BIGINT UNSIGNED NOT NULL COMMENT '退款单号',
  `order_id`        BIGINT UNSIGNED NOT NULL COMMENT '订单号',
  `user_id`         BIGINT UNSIGNED NOT NULL COMMENT '用户 id',
  `amount`          DECIMAL(10,2)   NOT NULL COMMENT '退款金额（元）',
  `status`          TINYINT         NOT NULL DEFAULT 0 COMMENT '0 待执行，1 成功，2 失败待人工（重试或放弃）',
  `reason`          VARCHAR(255)    DEFAULT NULL COMMENT '失败或放弃原因',
  `retry_count`     INT             NOT NULL DEFAULT 0 COMMENT '重试次数',
  `next_retry_time` DATETIME(3)     DEFAULT NULL COMMENT '下次重试时间',
  `stock_backed`    TINYINT         NOT NULL DEFAULT 0 COMMENT '0 未回补，1 已回补，回补幂等位',
  `create_time`     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `finish_time`     DATETIME(3)     DEFAULT NULL COMMENT '完成时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order` (`order_id`),
  KEY `idx_status_retry` (`status`, `next_retry_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '退款单';

CREATE TABLE `tb_local_message` (
  `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `biz_type`        VARCHAR(32)     NOT NULL COMMENT 'REFUND / SETTLE / STOCK_BACK',
  `biz_id`          VARCHAR(64)     NOT NULL COMMENT '业务唯一键',
  `payload`         JSON            NOT NULL COMMENT '消息体',
  `status`          TINYINT         NOT NULL DEFAULT 0 COMMENT '0 待投递，1 已投递，2 失败',
  `retry_count`     INT             NOT NULL DEFAULT 0 COMMENT '重试次数',
  `next_retry_time` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '下次重试时间',
  `create_time`     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `update_time`     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_biz` (`biz_type`, `biz_id`),
  KEY `idx_poll` (`status`, `next_retry_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci COMMENT = '本地消息表，保证业务与消息同事务';