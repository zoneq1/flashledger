package com.flashledger.user.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 管理端修改商户绑定店铺请求。
 */
public record UpdateMerchantShopRequest(@NotNull(message = "店铺不能为空") Long shopId) {
}
