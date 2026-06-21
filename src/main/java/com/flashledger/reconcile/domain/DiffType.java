package com.flashledger.reconcile.domain;

/**
 * 对账差异类型，与 {@code tb_reconcile_snapshot.diff_type} 取值一致。
 */
public enum DiffType {

    /** 台账有预扣、超过 60s 仍无 DB 订单。 */
    MISSING_ORDER,

    /** DB 已售 + Redis 库存 > 初始库存，通常意味着多扣/少扣不一致。 */
    EXTRA_ORDER,

    /** 台账为空但 Redis 库存与 DB 口径对不上。 */
    STOCK_DRIFT,

    /** 台账条目对应的 DB 订单已存在，属于 ZREM 失败残留。 */
    LINGERING
}