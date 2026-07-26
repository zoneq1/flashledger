package com.flashledger.wallet.dto;

import java.math.BigDecimal;

/**
 * 商户钱包返回体：总余额 = 可用余额 + 冻结余额。
 */
public record WalletVO(
        Long shopId,
        String shopName,
        BigDecimal availableBalance,
        BigDecimal frozenBalance,
        BigDecimal totalWithdrawn,
        BigDecimal totalBalance,
        String updateTime
) {
}
