package com.flashledger.wallet.dto;

import java.math.BigDecimal;

/**
 * 钱包流水单条：只记录总余额发生变化的入账与打款。
 */
public record WalletLedgerVO(
        Long id,
        String bizType,
        String bizId,
        BigDecimal amount,
        BigDecimal balanceAfter,
        String remark,
        String createTime
) {
}
