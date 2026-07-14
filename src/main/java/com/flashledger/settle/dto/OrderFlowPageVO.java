package com.flashledger.settle.dto;

import java.util.List;

/**
 * 商户流水分页返回体：records + total，page/size 回显本次查询口径。
 */
public record OrderFlowPageVO(
        List<OrderFlowVO> records,
        long total,
        int page,
        int size
) {
}
