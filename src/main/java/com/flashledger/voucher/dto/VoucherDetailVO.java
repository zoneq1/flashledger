package com.flashledger.voucher.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 券详情视图，字段与前端 mock 的券对象对齐。
 */
public record VoucherDetailVO(
        Long id,
        Long shopId,
        String shopName,
        String title,
        String subtitle,
        BigDecimal price,
        BigDecimal originalPrice,
        Integer stock,
        Integer total,
        Integer sold,
        LocalDateTime beginTime,
        LocalDateTime endTime,
        String tag,
        String cover,
        String notice,
        Integer type
) {
}