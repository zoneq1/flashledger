package com.flashledger.order.dto;

import java.math.BigDecimal;

/**
 * 订单视图，orderId 以字符串返回，避免前端发生长整型精度丢失。
 */
public record OrderVO(
        String orderId,
        Long voucherId,
        String voucherTitle,
        String shopName,
        String status,
        BigDecimal amount,
        String createTime,
        String payTime,
        String useTime,
        String verifyCode
) {
}