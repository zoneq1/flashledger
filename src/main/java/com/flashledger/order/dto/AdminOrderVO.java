package com.flashledger.order.dto;

import java.math.BigDecimal;

/**
 * 管理端全平台订单单条记录：orderId/userId 以字符串返回避免前端长整型精度丢失，
 * 时间为 yyyy-MM-dd HH:mm:ss。
 */
public record AdminOrderVO(
        Long shopId,
        String shopName,
        String userId,
        String orderId,
        String voucherTitle,
        BigDecimal amount,
        Integer status,
        String createTime,
        String payTime,
        String useTime,
        String refundTime,
        String refundId,
        Integer refundStatus,
        String refundReason
) {
}
