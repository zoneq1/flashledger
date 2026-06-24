package com.flashledger.order.dto;

/**
 * 普通券下单结果。
 */
public record OrderCreateVO(String orderId, String status, boolean duplicated) {
}