package com.flashledger.refund.dto;

import jakarta.validation.constraints.Size;

/**
 * 退款申请请求，reason 可选。
 */
public record RefundRequest(@Size(max = 255, message = "退款原因不能超过 255 字") String reason) {
}
