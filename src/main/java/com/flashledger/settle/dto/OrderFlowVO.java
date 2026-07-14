package com.flashledger.settle.dto;

import java.math.BigDecimal;

/**
 * 商户流水单条记录：orderId 以字符串返回避免前端长整型精度丢失，时间为 yyyy-MM-dd HH:mm:ss。
 */
public record OrderFlowVO(
        String orderId,
        Long voucherId,
        String voucherTitle,
        BigDecimal amount,
        Integer status,
        String createTime,
        String payTime,
        String useTime,
        String refundTime
) {
}
