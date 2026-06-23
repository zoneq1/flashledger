package com.flashledger.order.dto;

import java.util.List;

/**
 * 我的订单分页视图。
 */
public record OrderPageVO(
        List<OrderVO> records,
        long total
) {
}