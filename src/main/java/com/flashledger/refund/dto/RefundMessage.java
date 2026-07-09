package com.flashledger.refund.dto;

import java.math.BigDecimal;

/**
 * REFUND 本地消息与 MQ 消息体，消息 key 为 refundId。
 */
public record RefundMessage(Long refundId,
                            Long orderId,
                            Long userId,
                            Long voucherId,
                            BigDecimal amount,
                            String reason) {
}
