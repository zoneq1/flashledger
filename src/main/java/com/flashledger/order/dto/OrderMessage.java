package com.flashledger.order.dto;

import java.math.BigDecimal;

/**
 * 下单消息体，Redis 预扣成功后同步投递到 fl-order-topic。
 */
public record OrderMessage(
        Long orderId,
        Long userId,
        Long voucherId,
        BigDecimal amount,
        Long createTime
) {
}