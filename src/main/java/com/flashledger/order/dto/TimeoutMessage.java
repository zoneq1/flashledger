package com.flashledger.order.dto;

/**
 * 超时取消消息体，只携带订单 ID。
 */
public record TimeoutMessage(Long orderId) {
}