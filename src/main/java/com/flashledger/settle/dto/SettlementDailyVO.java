package com.flashledger.settle.dto;

import com.flashledger.settle.domain.SettlementDaily;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 日结单返回体：字段与设计文档 §4.3.6、§5.2 #12 对齐。
 */
public record SettlementDailyVO(
        Long id,
        Long shopId,
        LocalDate date,
        int orderCount,
        BigDecimal usedAmount,
        BigDecimal refundAmount,
        BigDecimal netAmount,
        BigDecimal commissionRate,
        BigDecimal platformFee,
        BigDecimal merchantAmount,
        int status) {

    /**
     * 实体转返回体。
     */
    public static SettlementDailyVO from(SettlementDaily daily) {
        return new SettlementDailyVO(
                daily.getId(),
                daily.getShopId(),
                daily.getStatDate(),
                daily.getOrderCount() == null ? 0 : daily.getOrderCount(),
                daily.getUsedAmount() == null ? BigDecimal.ZERO : daily.getUsedAmount(),
                daily.getRefundAmount() == null ? BigDecimal.ZERO : daily.getRefundAmount(),
                daily.getNetAmount() == null ? BigDecimal.ZERO : daily.getNetAmount(),
                daily.getCommissionRate() == null ? BigDecimal.ZERO : daily.getCommissionRate(),
                daily.getPlatformFee() == null ? BigDecimal.ZERO : daily.getPlatformFee(),
                daily.getMerchantAmount() == null ? BigDecimal.ZERO : daily.getMerchantAmount(),
                daily.getStatus() == null ? 0 : daily.getStatus());
    }
}
