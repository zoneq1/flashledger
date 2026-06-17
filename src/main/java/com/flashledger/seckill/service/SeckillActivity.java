package com.flashledger.seckill.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 秒杀活动快照，供预扣前的本地缓存使用。
 */
public record SeckillActivity(
        Long voucherId,
        BigDecimal payValue,
        LocalDateTime beginTime,
        LocalDateTime endTime
) {
}