package com.flashledger.wallet.dto;

import java.util.List;

/**
 * 钱包流水分页返回体。
 */
public record WalletLedgerPageVO(
        List<WalletLedgerVO> records,
        long total,
        int page,
        int size
) {
}
