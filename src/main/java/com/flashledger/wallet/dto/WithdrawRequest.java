package com.flashledger.wallet.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

/**
 * 商户提现申请入参：金额必须为正且最多两位小数，上限受可用余额约束。
 */
public record WithdrawRequest(
        @NotNull(message = "提现金额不能为空")
        @DecimalMin(value = "0.01", message = "提现金额必须大于 0")
        @Digits(integer = 10, fraction = 2, message = "提现金额最多两位小数")
        BigDecimal amount
) {
}
