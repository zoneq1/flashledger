package com.flashledger.shop.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/**
 * 管理员设置店铺佣金率请求：0~1，最多 4 位小数。
 */
public record CommissionRateRequest(
        @NotNull(message = "佣金率不能为空")
        @DecimalMin(value = "0.0", message = "佣金率不能小于 0")
        @DecimalMax(value = "1.0", message = "佣金率不能大于 1")
        @Digits(integer = 1, fraction = 4, message = "佣金率最多 4 位小数")
        BigDecimal commissionRate
) {
}
