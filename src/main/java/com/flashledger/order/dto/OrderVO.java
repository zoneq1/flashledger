package com.flashledger.order.dto;

import java.math.BigDecimal;

/**
 * 订单详情视图，orderId 以字符串返回。
 */
public record OrderVO(
        String orderId,
        Long voucherId,
        String status,
        BigDecimal amount,
        String createTime
) {
}