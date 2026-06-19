package com.flashledger.seckill.job;

import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.voucher.mapper.SeckillVoucherMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 发送失败补发任务：扫描在途台账，DB 无单则重新投递。
 * <p>对应设计文档 §6.1：发送失败不回滚预扣，接口返回 PENDING，由本任务兜底。</p>
 */
@Component
public class PendRetryJob {

    private static final Logger log = LoggerFactory.getLogger(PendRetryJob.class);

    private static final String PEND_PREFIX = "seckill:pend:";
    private static final String RETRY_PREFIX = "seckill:retry:";
    private static final String META_PREFIX = "seckill:order:meta:";
    private static final long RETRY_TTL_SECONDS = 86_400L;
    private static final long ALERT_NEXT_MS = 3_600_000L;

    private final StringRedisTemplate redis;
    private final SeckillVoucherMapper seckillVoucherMapper;
    private final VoucherOrderMapper voucherOrderMapper;
    private final OrderProducer orderProducer;

    @Value("${flashledger.seckill.pend-retry.stale-ms:5000}")
    private long staleMs;

    @Value("${flashledger.seckill.pend-retry.limit:500}")
    private long limit;

    @Value("${flashledger.seckill.pend-retry.max-send-retry:3}")
    private int maxSendRetry;

    @Value("${flashledger.seckill.pend-retry.backoff-base-ms:5000}")
    private long backoffBaseMs;

    public PendRetryJob(StringRedisTemplate redis,
                        SeckillVoucherMapper seckillVoucherMapper,
                        VoucherOrderMapper voucherOrderMapper,
                        OrderProducer orderProducer) {
        this.redis = redis;
        this.seckillVoucherMapper = seckillVoucherMapper;
        this.voucherOrderMapper = voucherOrderMapper;
        this.orderProducer = orderProducer;
    }

    /**
     * 补发一轮；方法公开便于测试直接调用，定时触发由 MqOrderConfig 的 @EnableScheduling 开启。
     */
    @Scheduled(fixedDelayString = "${flashledger.seckill.pend-retry.interval-ms:5000}")
    public void retryOnce() {
        long now = System.currentTimeMillis();
        List<Long> voucherIds;
        try {
            // 在途台账 TTL 是活动结束 + 1 天，向前多看 1 天即可覆盖已结束但未过期的活动
            voucherIds = seckillVoucherMapper.selectRetryableVoucherIds(
                    LocalDateTime.now().minusDays(1));
        } catch (Exception e) {
            log.error("补发扫描活动失败", e);
            return;
        }

        for (Long voucherId : voucherIds) {
            try {
                retryVoucher(voucherId, now);
            } catch (Exception e) {
                log.error("补发活动失败 voucherId={}", voucherId, e);
            }
        }
    }

    private void retryVoucher(Long voucherId, long now) {
        String pendKey = PEND_PREFIX + voucherId;
        Set<String> members = redis.opsForZSet()
                .rangeByScore(pendKey, 0, now - staleMs, 0, limit);
        if (members == null || members.isEmpty()) {
            return;
        }

        String retryKey = RETRY_PREFIX + voucherId;
        for (String member : members) {
            int split = member.indexOf(':');
            if (split <= 0) {
                log.warn("在途台账成员格式异常 member={}", member);
                redis.opsForZSet().remove(pendKey, member);
                continue;
            }

            long userId;
            long orderId;
            try {
                userId = Long.parseLong(member.substring(0, split));
                orderId = Long.parseLong(member.substring(split + 1));
            } catch (NumberFormatException e) {
                log.warn("在途台账成员数字异常 member={}", member);
                redis.opsForZSet().remove(pendKey, member);
                continue;
            }

            RetryState state = readState(retryKey, orderId);
            if (state.nextAt() > now) {
                continue;
            }

            VoucherOrder existing = voucherOrderMapper.selectById(orderId);
            if (existing != null) {
                // 消费已经落库，预扣台账可以解除
                removeEntry(pendKey, retryKey, member, orderId);
                continue;
            }

            Map<Object, Object> meta = redis.opsForHash().entries(META_PREFIX + orderId);
            if (meta.isEmpty()) {
                log.error("在途台账缺少订单元数据，转人工对账 orderId={} voucherId={}", orderId, voucherId);
                writeState(retryKey, orderId, state.count(), now + ALERT_NEXT_MS);
                continue;
            }

            Long metaVoucherId = asLong(meta.get("voucherId"));
            BigDecimal amount = asDecimal(meta.get("amount"));
            Long createTime = asLong(meta.get("createTime"));
            if (metaVoucherId == null || amount == null || createTime == null) {
                log.error("在途台账订单元数据不完整，转人工对账 orderId={}", orderId);
                writeState(retryKey, orderId, state.count(), now + ALERT_NEXT_MS);
                continue;
            }

            if (state.count() >= maxSendRetry) {
                // 达到上限后不再发送，保留台账等待对账
                writeState(retryKey, orderId, state.count(), now + ALERT_NEXT_MS);
                continue;
            }

            boolean sent = false;
            try {
                sent = orderProducer.send(new OrderMessage(
                        orderId, userId, metaVoucherId, amount, createTime));
            } catch (Exception e) {
                log.warn("补发消息异常 orderId={} voucherId={}", orderId, voucherId, e);
            }

            int nextCount = state.count() + 1;
            long nextAt = now + backoffBaseMs * (1L << state.count());
            if (nextCount >= maxSendRetry) {
                nextAt = now + ALERT_NEXT_MS;
                log.error("发送失败补发达上限，转人工对账 orderId={} voucherId={} attempts={}",
                        orderId, voucherId, nextCount);
            }
            writeState(retryKey, orderId, nextCount, nextAt);

            if (!sent) {
                log.warn("补发未确认 orderId={} voucherId={} nextAt={}", orderId, voucherId, nextAt);
            }
        }
    }

    private RetryState readState(String retryKey, long orderId) {
        String value = (String) redis.opsForHash().get(retryKey, String.valueOf(orderId));
        if (value == null) {
            return new RetryState(0, 0);
        }
        String[] parts = value.split(":", 2);
        try {
            int count = Integer.parseInt(parts[0]);
            long nextAt = parts.length > 1 ? Long.parseLong(parts[1]) : 0;
            return new RetryState(Math.max(0, count), Math.max(0, nextAt));
        } catch (NumberFormatException e) {
            log.warn("补发状态格式异常 value={} orderId={}", value, orderId);
            return new RetryState(0, 0);
        }
    }

    private void writeState(String retryKey, long orderId, int count, long nextAt) {
        redis.opsForHash().put(retryKey, String.valueOf(orderId), count + ":" + nextAt);
        redis.expire(retryKey, Duration.ofSeconds(RETRY_TTL_SECONDS));
    }

    private void removeEntry(String pendKey, String retryKey, String member, long orderId) {
        redis.opsForZSet().remove(pendKey, member);
        redis.opsForHash().delete(retryKey, String.valueOf(orderId));
        log.debug("补发成功解除台账 orderId={}", orderId);
    }

    private Long asLong(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private BigDecimal asDecimal(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private record RetryState(int count, long nextAt) {
    }
}