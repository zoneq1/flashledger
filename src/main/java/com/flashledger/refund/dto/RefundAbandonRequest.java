package com.flashledger.refund.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 管理员放弃退款失败退款单的入参。
 */
public record RefundAbandonRequest(
        @NotBlank(message = "放弃原因不能为空")
        @Size(max = 255, message = "放弃原因最多 255 字")
        String reason
) {
}
