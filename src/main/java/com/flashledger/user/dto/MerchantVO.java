package com.flashledger.user.dto;

import java.math.BigDecimal;

/**
 * 管理端商户账号视图：包含绑定店铺、店铺佣金率与启停状态。
 */
public record MerchantVO(
        Long id,
        String phone,
        String nickName,
        Long shopId,
        String shopName,
        BigDecimal commissionRate,
        Integer status
) {
}
