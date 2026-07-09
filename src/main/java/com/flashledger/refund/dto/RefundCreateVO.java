package com.flashledger.refund.dto;

/**
 * 退款申请响应：退款单号与当前退款状态（PROCESSING / REFUNDED）。
 */
public record RefundCreateVO(Long refundId, String status) {
}
