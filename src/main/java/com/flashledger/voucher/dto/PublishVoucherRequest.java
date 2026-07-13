package com.flashledger.voucher.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 管理端券发布/下架请求，action 支持 PUBLISH 与 UNPUBLISH。
 */
public record PublishVoucherRequest(@NotBlank String action) {
}
