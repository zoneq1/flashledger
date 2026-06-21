-- W2-G：对账快照表。按 §4.3.7 提前到 W2 建，供 ReconcileJob 每轮留痕。
CREATE TABLE `tb_reconcile_snapshot` (
  `id`          bigint unsigned NOT NULL AUTO_INCREMENT,
  `voucher_id`  bigint unsigned NOT NULL,
  `stat_time`   datetime(3) NOT NULL,
  `init_stock`  int NOT NULL,
  `db_sold`     int NOT NULL,
  `redis_stock` int NOT NULL,
  `in_flight`   int NOT NULL COMMENT '在途台账条数 ZCARD(seckill:pend:{vid})',
  `diff`        int NOT NULL COMMENT 'init - (sold + redis + in_flight)，正常为 0',
  `diff_type`   varchar(16) DEFAULT NULL COMMENT 'MISSING_ORDER / EXTRA_ORDER / STOCK_DRIFT / LINGERING',
  `detail`      json DEFAULT NULL,
  `create_time` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_voucher_time` (`voucher_id`, `stat_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='对账快照';