package com.flashledger.refund.dto;

/**
 * 人工放弃退款后的订单与退款单状态；长整型 id 以字符串返回避免前端精度丢失。
 */
public record RefundAbandonVO(
        String orderId,
        Integer orderStatus,
        String refundId,
        Integer refundStatus
) {
}
