package com.flashledger.verify.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 核销请求：券码 + 当前操作商户。
 */
public record VerifyRequest(
        @NotBlank(message = "券码不能为空")
        String verifyCode,

        @NotNull(message = "商户 id 不能为空")
        Long shopId
) {
}
