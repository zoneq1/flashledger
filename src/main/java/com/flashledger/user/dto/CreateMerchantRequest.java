package com.flashledger.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * 管理端创建商户账号请求：手机号 + 绑定店铺。
 */
public record CreateMerchantRequest(
        @NotBlank(message = "手机号不能为空")
        @Pattern(regexp = "^1\\d{10}$", message = "手机号格式不正确")
        String phone,

        @NotNull(message = "店铺不能为空")
        Long shopId
) {
}
