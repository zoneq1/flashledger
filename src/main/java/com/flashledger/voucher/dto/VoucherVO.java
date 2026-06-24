package com.flashledger.voucher.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 券列表视图。
 */
public record VoucherVO(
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
        Integer type
) {
}