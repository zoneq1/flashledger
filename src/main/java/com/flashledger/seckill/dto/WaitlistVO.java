package com.flashledger.seckill.dto;

/**
 * 候补状态返回：state 为 NONE/WAITING/CONVERTED/CANCELLED/EXPIRED，
 * position 为 1 起始的排队名次，waitingCount 为当前候补人数。
 */
public record WaitlistVO(
        String state,
        Long position,
        Long waitingCount,
        String orderId
) {
}
