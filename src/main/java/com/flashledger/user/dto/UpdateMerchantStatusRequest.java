package com.flashledger.user.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * 管理端启用/停用商户请求：status=1 启用，status=0 停用。
 */
public record UpdateMerchantStatusRequest(
        @NotNull(message = "状态不能为空")
        @Min(0)
        @Max(1)
        Integer status
) {
}
