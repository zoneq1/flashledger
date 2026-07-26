package com.flashledger.wallet.dto;

import java.math.BigDecimal;

/**
 * 提现申请返回体：0 待审核，1 已打款，2 已驳回。
 */
public record WithdrawalVO(
        Long id,
        Long shopId,
        String shopName,
        BigDecimal amount,
        Integer status,
        String applyTime,
        String auditTime,
        String rejectReason
) {
}
