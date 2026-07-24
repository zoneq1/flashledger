package com.flashledger.refund.service;

import com.flashledger.infra.outbox.OutboxService;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.refund.domain.RefundOrder;
import com.flashledger.refund.dto.RefundMessage;
import com.flashledger.refund.mapper.RefundOrderMapper;
import com.flashledger.seckill.service.WaitlistService;
import com.flashledger.voucher.domain.SeckillVoucher;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 退款执行：调网关后，同一事务内回补 DB 库存、更新退款单终态、订单 5→6；
 * 事务后按活动是否结束选择 Redis 回补或写 STOCK_BACK 待运营核对。
 */
@Service
public class RefundExecuteService {

    private static final Logger log = LoggerFactory.getLogger(RefundExecuteService.class);

    private static final String BIZ_TYPE_STOCK_BACK = "STOCK_BACK";
    private static final int REASON_MAX_LENGTH = 255;

    /**
     * 与超时取消共用的释放脚本：回补 Redis 库存、删除在途占位与订单快照。
     */
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>();

    static {
        RELEASE_SCRIPT.setLocation(new ClassPathResource("lua/timeout-cancel.lua"));
        RELEASE_SCRIPT.setResultType(Long.class);
    }

    private final RefundOrderMapper refundOrderMapper;
    private final VoucherOrderMapper orderMapper;
    private final VoucherMapper voucherMapper;
    private final SeckillVoucherMapper seckillVoucherMapper;
    private final RefundGateway refundGateway;
    private final OutboxService outboxService;
    private final StringRedisTemplate redis;
    private final TransactionTemplate transactionTemplate;
    private final WaitlistService waitlistService;

    public RefundExecuteService(RefundOrderMapper refundOrderMapper,
                                VoucherOrderMapper orderMapper,
                                VoucherMapper voucherMapper,
                                SeckillVoucherMapper seckillVoucherMapper,
                                RefundGateway refundGateway,
                                OutboxService outboxService,
                                StringRedisTemplate redis,
                                TransactionTemplate transactionTemplate,
                                WaitlistService waitlistService) {
        this.refundOrderMapper = refundOrderMapper;
        this.orderMapper = orderMapper;
        this.voucherMapper = voucherMapper;
        this.seckillVoucherMapper = seckillVoucherMapper;
        this.refundGateway = refundGateway;
        this.outboxService = outboxService;
        this.redis = redis;
        this.transactionTemplate = transactionTemplate;
        this.waitlistService = waitlistService;
    }

    /**
     * 执行退款；网关或 DB 异常向上抛出，由消费者返回 Broker 重投。
     */
    public void execute(RefundMessage message) {
        RefundOrder refund = refundOrderMapper.selectById(message.refundId());
        if (refund == null) {
            log.warn("退款单不存在，跳过消息 refundId={} orderId={}",
                    message.refundId(), message.orderId());
            return;
        }
        if (!Integer.valueOf(0).equals(refund.getStatus())
                || Integer.valueOf(1).equals(refund.getStockBacked())) {
            log.info("退款单已处理或已终态，跳过消息 refundId={} status={} stockBacked={}",
                    message.refundId(), refund.getStatus(), refund.getStockBacked());
            return;
        }

        Voucher voucher = voucherMapper.selectById(message.voucherId());
        if (voucher == null) {
            throw new IllegalStateException("退款券不存在 voucherId=" + message.voucherId());
        }
        boolean ordinary = Integer.valueOf(0).equals(voucher.getType());

        refundGateway.refund(message);

        LocalDateTime now = LocalDateTime.now();
        Boolean done = transactionTemplate.execute(tx -> {
            int backed = refundOrderMapper.markBacked(message.refundId(), now);
            if (backed == 0) {
                return false;
            }
            int refunded = orderMapper.markRefunded(message.orderId(), now);
            if (refunded == 0) {
                throw new IllegalStateException("订单不在退款中状态 orderId=" + message.orderId());
            }
            int restored = ordinary
                    ? voucherMapper.restoreStock(message.voucherId())
                    : seckillVoucherMapper.restoreStock(message.voucherId());
            if (restored == 0) {
                throw new IllegalStateException("退款库存回补失败 voucherId=" + message.voucherId());
            }
            return true;
        });
        if (!Boolean.TRUE.equals(done)) {
            log.info("退款回补幂等跳过 refundId={} orderId={}", message.refundId(), message.orderId());
            return;
        }

        if (ordinary) {
            log.info("退款完成 refundId={} orderId={} ordinary=true", message.refundId(), message.orderId());
            return;
        }

        SeckillVoucher seckill = seckillVoucherMapper.selectById(message.voucherId());
        LocalDateTime endTime = seckill == null ? null : seckill.getEndTime();
        if (endTime != null && now.isBefore(endTime)) {
            releaseSeckill(message);
        } else {
            writeStockBack(message);
        }
        try {
            waitlistService.promote(message.voucherId());
        } catch (Exception e) {
            log.warn("退款后候补递补触发异常 voucherId={}", message.voucherId(), e);
        }
        log.info("退款完成 refundId={} orderId={} voucherId={}",
                message.refundId(), message.orderId(), message.voucherId());
    }

    /**
     * 消费失败：非终态累计 retry_count；最后一次重投失败时退款单置失败待人工。
     */
    public void recordFailure(Long refundId, String reason, boolean terminal) {
        String safeReason = reason == null || reason.isBlank() ? "退款执行失败" : reason.trim();
        if (safeReason.length() > REASON_MAX_LENGTH) {
            safeReason = safeReason.substring(0, REASON_MAX_LENGTH);
        }
        try {
            if (terminal) {
                int rows = refundOrderMapper.markFailed(refundId, safeReason, LocalDateTime.now());
                log.error("退款消费重试耗尽，退款单转失败待人工 refundId={} rows={} reason={}",
                        refundId, rows, safeReason);
            } else {
                int rows = refundOrderMapper.incrementRetryCount(refundId);
                log.warn("退款消费失败，等待 MQ 重投 refundId={} rows={} reason={}",
                        refundId, rows, safeReason);
            }
        } catch (Exception e) {
            log.error("退款失败记录写入异常 refundId={}", refundId, e);
        }
    }

    /**
     * 活动进行中：回补 Redis 库存并释放活跃订单资格；失败只告警，由对账收敛。
     */
    private void releaseSeckill(RefundMessage message) {
        try {
            List<String> keys = List.of(
                    "seckill:stock:" + message.voucherId(),
                    "seckill:pend:" + message.voucherId(),
                    "seckill:retry:" + message.voucherId(),
                    "seckill:order:meta:" + message.orderId(),
                    "seckill:order:" + message.voucherId());
            redis.execute(RELEASE_SCRIPT, keys,
                    String.valueOf(message.userId()),
                    String.valueOf(message.orderId()),
                    String.valueOf(message.voucherId()));
        } catch (Exception e) {
            log.error("退款 Redis 回补失败，等待对账收敛 orderId={} voucherId={}",
                    message.orderId(), message.voucherId(), e);
        }
    }

    /**
     * 活动已结束：DB 库存已回补，写 STOCK_BACK 本地消息供运营核对，不投递。
     */
    private void writeStockBack(RefundMessage message) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("orderId", String.valueOf(message.orderId()));
            payload.put("refundId", String.valueOf(message.refundId()));
            payload.put("voucherId", message.voucherId());
            payload.put("amount", message.amount());
            payload.put("reason", "活动已结束");
            outboxService.save(BIZ_TYPE_STOCK_BACK, String.valueOf(message.refundId()), payload);
        } catch (Exception e) {
            log.error("STOCK_BACK 本地消息写入失败 refundId={} orderId={}",
                    message.refundId(), message.orderId(), e);
        }
    }
}
