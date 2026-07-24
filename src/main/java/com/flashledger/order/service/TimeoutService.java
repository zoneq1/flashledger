package com.flashledger.order.service;

import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.seckill.service.WaitlistService;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.mapper.SeckillVoucherMapper;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 超时取消：DB 条件更新是唯一裁决，事务提交后回补 Redis 台账。
 */
@Service
public class TimeoutService {

    private static final Logger log = LoggerFactory.getLogger(TimeoutService.class);

    private static final DefaultRedisScript<Long> TIMEOUT_SCRIPT = new DefaultRedisScript<>();

    static {
        TIMEOUT_SCRIPT.setLocation(new ClassPathResource("lua/timeout-cancel.lua"));
        TIMEOUT_SCRIPT.setResultType(Long.class);
    }

    private final VoucherOrderMapper orderMapper;
    private final SeckillVoucherMapper seckillVoucherMapper;
    private final VoucherMapper voucherMapper;
    private final StringRedisTemplate redis;
    private final TransactionTemplate transactionTemplate;
    private final WaitlistService waitlistService;

    public TimeoutService(VoucherOrderMapper orderMapper,
                          SeckillVoucherMapper seckillVoucherMapper,
                          VoucherMapper voucherMapper,
                          StringRedisTemplate redis,
                          TransactionTemplate transactionTemplate,
                          WaitlistService waitlistService) {
        this.orderMapper = orderMapper;
        this.seckillVoucherMapper = seckillVoucherMapper;
        this.voucherMapper = voucherMapper;
        this.redis = redis;
        this.transactionTemplate = transactionTemplate;
        this.waitlistService = waitlistService;
    }

    /**
     * 取消未支付订单。
     */
    public CancelOutcome cancel(Long orderId) {
        VoucherOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            return CancelOutcome.MISSING;
        }
        if (Integer.valueOf(4).equals(order.getStatus())) {
            return CancelOutcome.ALREADY_CANCELED;
        }
        if (!Integer.valueOf(1).equals(order.getStatus())) {
            return CancelOutcome.NOT_CANCELABLE;
        }

        Voucher voucher = voucherMapper.selectById(order.getVoucherId());
        boolean ordinary = voucher != null && Integer.valueOf(0).equals(voucher.getType());

        Boolean canceled = transactionTemplate.execute(status -> {
            int rows = orderMapper.cancelIfUnpaid(orderId, LocalDateTime.now());
            if (rows == 0) {
                return Boolean.FALSE;
            }
            int restored = ordinary
                    ? voucherMapper.restoreStock(order.getVoucherId())
                    : seckillVoucherMapper.restoreStock(order.getVoucherId());
            if (restored == 0) {
                throw new IllegalStateException("取消回补库存失败，voucherId=" + order.getVoucherId());
            }
            return Boolean.TRUE;
        });

        if (!Boolean.TRUE.equals(canceled)) {
            VoucherOrder latest = orderMapper.selectById(orderId);
            if (latest != null && Integer.valueOf(4).equals(latest.getStatus())) {
                return CancelOutcome.ALREADY_CANCELED;
            }
            return CancelOutcome.NOT_CANCELABLE;
        }

        // DB 已提交：普通券没有 Redis 台账；秒杀券才回补 Redis，失败不回滚
        if (!ordinary) {
            try {
                redis.execute(
                        TIMEOUT_SCRIPT,
                        List.of(
                                "seckill:stock:" + order.getVoucherId(),
                                "seckill:pend:" + order.getVoucherId(),
                                "seckill:retry:" + order.getVoucherId(),
                                "seckill:order:meta:" + orderId,
                                "seckill:order:" + order.getVoucherId()),
                        String.valueOf(order.getUserId()),
                        String.valueOf(orderId),
                        String.valueOf(order.getVoucherId()));
            } catch (Exception e) {
                log.error("超时取消后 Redis 回补失败 orderId={} voucherId={}",
                        orderId, order.getVoucherId(), e);
            }
            try {
                waitlistService.promote(order.getVoucherId());
            } catch (Exception e) {
                log.warn("超时取消后候补递补触发异常 voucherId={}", order.getVoucherId(), e);
            }
        }

        log.info("订单取消完成 orderId={} voucherId={}", orderId, order.getVoucherId());
        return CancelOutcome.CANCELED;
    }

    /**
     * 取消结果。
     */
    public enum CancelOutcome {
        CANCELED,
        ALREADY_CANCELED,
        NOT_CANCELABLE,
        MISSING
    }
}