package com.flashledger.seckill.service;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.metrics.OrderMetrics;
import com.flashledger.infra.mq.OrderProducer;
import com.flashledger.infra.mq.TimeoutProducer;
import com.flashledger.infra.redis.RedisIdWorker;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.dto.TimeoutMessage;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.seckill.dto.SeckillResponse;
import com.flashledger.user.service.PurchaseGuard;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.mapper.VoucherMapper;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 秒杀主链路：活动校验、Redis 原子预扣、同步投递下单消息。
 */
@Service
public class SeckillService {

    private static final Logger log = LoggerFactory.getLogger(SeckillService.class);

    private static final DefaultRedisScript<List> SECKILL_SCRIPT = new DefaultRedisScript<>();

    static {
        SECKILL_SCRIPT.setLocation(new ClassPathResource("lua/seckill.lua"));
        SECKILL_SCRIPT.setResultType(List.class);
    }

    private final SeckillActivityCache activityCache;
    private final VoucherMapper voucherMapper;
    private final RedisIdWorker idWorker;
    private final StringRedisTemplate redis;
    private final OrderProducer orderProducer;
    private final TimeoutProducer timeoutProducer;
    private final VoucherOrderMapper orderMapper;
    private final OrderMetrics metrics;
    private final PurchaseGuard purchaseGuard;

    public SeckillService(SeckillActivityCache activityCache,
                          VoucherMapper voucherMapper,
                          RedisIdWorker idWorker,
                          StringRedisTemplate redis,
                          OrderProducer orderProducer,
                          TimeoutProducer timeoutProducer,
                          VoucherOrderMapper orderMapper,
                          OrderMetrics metrics,
                          PurchaseGuard purchaseGuard) {
        this.activityCache = activityCache;
        this.voucherMapper = voucherMapper;
        this.idWorker = idWorker;
        this.redis = redis;
        this.orderProducer = orderProducer;
        this.timeoutProducer = timeoutProducer;
        this.orderMapper = orderMapper;
        this.metrics = metrics;
        this.purchaseGuard = purchaseGuard;
    }

    /**
     * 秒杀入口：记录结果与耗时，业务异常按结果归类后原样抛出。
     */
    public SeckillResponse seckill(Long voucherId, Long userId) {
        Timer.Sample sample = metrics.startOrder();
        String result = "error";
        try {
            SeckillResponse response = doSeckill(voucherId, userId);
            result = response.duplicated() ? "duplicate" : "ok";
            return response;
        } catch (BizException e) {
            result = e.getResultCode() == ResultCode.STOCK_EXHAUSTED ? "sold_out" : "error";
            throw e;
        } finally {
            metrics.orderResult(result);
            metrics.stopOrder(sample);
        }
    }

    private SeckillResponse doSeckill(Long voucherId, Long userId) {
        purchaseGuard.requirePurchaser(userId);
        SeckillActivity activity = activityCache.get(voucherId);
        if (activity == null) {
            Voucher voucher = voucherMapper.selectById(voucherId);
            if (voucher != null && Integer.valueOf(0).equals(voucher.getType())) {
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "普通券请走下单接口");
            }
            throw new BizException(ResultCode.NOT_FOUND, "券不存在或不是秒杀券");
        }

        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(activity.beginTime()) || now.isAfter(activity.endTime())) {
            throw new BizException(ResultCode.STOCK_EXHAUSTED, "秒杀未开始或已结束");
        }

        long orderId = idWorker.nextId();
        long createdAt = System.currentTimeMillis();
        long ttl = Math.max(60,
                Duration.between(now, activity.endTime()).plusDays(1).getSeconds());

        List<?> result = redis.execute(
                SECKILL_SCRIPT,
                List.of(
                        "seckill:stock:" + voucherId,
                        "seckill:order:" + voucherId,
                        "seckill:pend:" + voucherId,
                        "seckill:order:meta:" + orderId),
                String.valueOf(userId),
                String.valueOf(orderId),
                String.valueOf(createdAt),
                String.valueOf(voucherId),
                activity.payValue().toPlainString(),
                String.valueOf(ttl));

        if (result == null || result.size() < 2) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "秒杀脚本返回异常");
        }

        int code = ((Number) result.get(0)).intValue();
        String resultOrderId = asText(result.get(1));

        // 重复参与：返回原订单真实状态，不重复扣库存、不重复投递
        if (code == -2) {
            VoucherOrder existing = orderMapper.selectById(parseId(resultOrderId));
            return new SeckillResponse(resultOrderId, statusText(existing == null ? null : existing.getStatus()), true);
        }
        if (code == -1 || code == -3) {
            throw new BizException(ResultCode.STOCK_EXHAUSTED);
        }
        if (code != 0) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "秒杀脚本返回未知状态");
        }

        boolean sent = false;
        try {
            sent = orderProducer.send(new OrderMessage(
                    orderId, userId, voucherId, activity.payValue(), createdAt));
        } catch (Exception e) {
            // 发送失败不回滚 Redis 预扣：台账保留，由 PendRetryJob 补发
            log.error("下单消息发送异常 orderId={} voucherId={}", orderId, voucherId, e);
        }
        if (!sent) {
            log.warn("下单消息发送失败 orderId={} voucherId={}", orderId, voucherId);
        }

        // 延时取消消息失败不阻塞响应，由 TimeoutScanJob 兜底
        try {
            boolean timeoutSent = timeoutProducer.send(orderId);
            if (!timeoutSent) {
                log.warn("超时取消消息发送失败 orderId={} voucherId={}", orderId, voucherId);
            }
        } catch (Exception e) {
            log.error("超时取消消息发送异常 orderId={} voucherId={}", orderId, voucherId, e);
        }

        return new SeckillResponse(String.valueOf(orderId), "PENDING", false);
    }

    private long parseId(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private String statusText(Integer status) {
        if (status == null) {
            return "PENDING";
        }
        return switch (status) {
            case 2 -> "PAID";
            case 3 -> "USED";
            case 4 -> "CANCELLED";
            case 5 -> "REFUNDING";
            case 6 -> "REFUNDED";
            default -> "PENDING";
        };
    }

    private String asText(Object value) {
        if (value instanceof byte[] bytes) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        return String.valueOf(value);
    }
}