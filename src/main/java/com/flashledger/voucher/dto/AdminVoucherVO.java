package com.flashledger.voucher.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 管理端券视图：包含状态与库存基准，供创建、列表、发布/下架接口返回。
 */
public record AdminVoucherVO(
        Long id,
        Long shopId,
        String shopName,
        String title,
        String subtitle,
        String rules,
        BigDecimal payValue,
        BigDecimal actualValue,
        Integer type,
        Integer status,
        Integer stock,
        Integer total,
        Integer sold,
        LocalDateTime beginTime,
        LocalDateTime endTime
) {
}
