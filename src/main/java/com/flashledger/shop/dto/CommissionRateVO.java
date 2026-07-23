package com.flashledger.shop.dto;

import java.math.BigDecimal;

/**
 * 店铺佣金率返回体。
 */
public record CommissionRateVO(
        Long shopId,
        BigDecimal commissionRate
) {
}
