package com.flashledger.order.dto;

import java.util.List;

/**
 * 管理端全平台订单分页返回体：records + total，page/size 回显本次查询口径。
 */
public record AdminOrderPageVO(
        List<AdminOrderVO> records,
        long total,
        int page,
        int size
) {
}
