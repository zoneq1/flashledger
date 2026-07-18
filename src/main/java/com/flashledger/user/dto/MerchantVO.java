package com.flashledger.user.dto;

/**
 * 管理端商户账号视图：包含绑定店铺与启停状态。
 */
public record MerchantVO(
        Long id,
        String phone,
        String nickName,
        Long shopId,
        String shopName,
        Integer status
) {
}
