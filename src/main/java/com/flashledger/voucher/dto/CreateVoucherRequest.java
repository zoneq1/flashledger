package com.flashledger.voucher.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 管理端创建券请求。
 * <p>库存一次性设定：秒杀券写入 init_stock 作为对账基准，创建后不提供修改入口。</p>
 */
public record CreateVoucherRequest(
        @NotNull Long shopId,
        @NotBlank @Size(max = 255) String title,
        @Size(max = 255) String subTitle,
        @Size(max = 1024) String rules,
        @NotNull @DecimalMin(value = "0.01") BigDecimal payValue,
        @NotNull @DecimalMin(value = "0.01") BigDecimal actualValue,
        @NotNull @Min(0) @Max(1) Integer type,
        @NotNull @Min(1) Integer stock,
        @NotNull LocalDateTime beginTime,
        @NotNull LocalDateTime endTime
) {
}
