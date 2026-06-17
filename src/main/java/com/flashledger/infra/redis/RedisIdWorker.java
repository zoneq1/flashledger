package com.flashledger.infra.redis;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * 订单号生成器：秒级时间戳左移 32 位 + Redis 当日自增序列。
 * <p>使用秒而不是毫秒，毫秒左移 32 位会超过 long 上限。</p>
 */
@Component
public class RedisIdWorker {

    private static final DateTimeFormatter DAY_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final StringRedisTemplate redis;

    public RedisIdWorker(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public long nextId() {
        String key = "id:incr:" + LocalDate.now().format(DAY_FORMAT);
        Long seq = redis.opsForValue().increment(key);
        if (seq == null) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "订单号生成失败");
        }
        if (seq == 1L) {
            redis.expire(key, Duration.ofDays(2));
        }
        long seconds = Instant.now().getEpochSecond();
        return (seconds << 32) | (seq & 0xFFFFFFFFL);
    }
}