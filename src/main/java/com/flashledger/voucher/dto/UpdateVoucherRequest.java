package com.flashledger.voucher.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 编辑券请求：只允许修改展示信息与活动时间，库存、类型、店铺和状态不在此修改。
 */
public record UpdateVoucherRequest(
        @NotBlank @Size(max = 255) String title,
        @Size(max = 255) String subTitle,
        @Size(max = 1024) String rules,
        @NotNull @DecimalMin(value = "0.01") BigDecimal payValue,
        @NotNull @DecimalMin(value = "0.01") BigDecimal actualValue,
        @NotNull LocalDateTime beginTime,
        @NotNull LocalDateTime endTime
) {
}
