package com.flashledger.wallet.dto;

import java.util.List;

/**
 * 提现申请分页返回体。
 */
public record WithdrawalPageVO(
        List<WithdrawalVO> records,
        long total,
        int page,
        int size
) {
}
