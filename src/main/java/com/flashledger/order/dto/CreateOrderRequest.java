package com.flashledger.order.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 普通券下单请求。
 */
public record CreateOrderRequest(@NotNull Long voucherId) {
}