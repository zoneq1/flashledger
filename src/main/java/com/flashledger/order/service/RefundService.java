package com.flashledger.order.service;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.dto.OrderVO;
import com.flashledger.order.mapper.VoucherOrderMapper;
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
 * 演示退款：已支付订单同步 2→6，回补库存并释放活跃订单资格。
 *
 * <p>不写退款单、不发 MQ，与文档 §6.4 的异步退款不同；W4 再替换为
 * “2→5→6 + tb_refund_order + 本地消息表”的完整实现。</p>
 */
@Service
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);

    /**
     * 与超时取消共用的释放脚本：回补 Redis 库存、删除在途占位与订单快照。
     */
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>();

    static {
        RELEASE_SCRIPT.setLocation(new ClassPathResource("lua/timeout-cancel.lua"));
        RELEASE_SCRIPT.setResultType(Long.class);
    }

    private final VoucherOrderMapper orderMapper;
    private final VoucherMapper voucherMapper;
    private final SeckillVoucherMapper seckillVoucherMapper;
    private final StringRedisTemplate redis;
    private final TransactionTemplate transactionTemplate;
    private final OrderService orderService;

    public RefundService(VoucherOrderMapper orderMapper,
                         VoucherMapper voucherMapper,
                         SeckillVoucherMapper seckillVoucherMapper,
                         StringRedisTemplate redis,
                         TransactionTemplate transactionTemplate,
                         OrderService orderService) {
        this.orderMapper = orderMapper;
        this.voucherMapper = voucherMapper;
        this.seckillVoucherMapper = seckillVoucherMapper;
        this.redis = redis;
        this.transactionTemplate = transactionTemplate;
        this.orderService = orderService;
    }

    /**
     * 退款入口：归属校验、状态 CAS、库存回补、Redis 释放。
     */
    public OrderVO refund(Long orderId) {
        Long userId = AuthContext.getUserId();
        VoucherOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        if (!userId.equals(order.getUserId())) {
            throw new BizException(ResultCode.FORBIDDEN);
        }
        if (Integer.valueOf(6).equals(order.getStatus())) {
            return orderService.detail(orderId);
        }
        if (!Integer.valueOf(2).equals(order.getStatus())) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "仅已支付订单可退款");
        }

        Voucher voucher = voucherMapper.selectById(order.getVoucherId());
        if (voucher == null) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        boolean ordinary = Integer.valueOf(0).equals(voucher.getType());
        LocalDateTime refundTime = LocalDateTime.now();

        Boolean refunded = transactionTemplate.execute(status -> {
            int rows = orderMapper.refundIfPaid(orderId, userId, refundTime);
            if (rows == 0) {
                return false;
            }
            int restored = ordinary
                    ? voucherMapper.restoreStock(order.getVoucherId())
                    : seckillVoucherMapper.restoreStock(order.getVoucherId());
            if (restored == 0) {
                throw new BizException(ResultCode.SYSTEM_ERROR, "退款库存回补失败");
            }
            return true;
        });

        if (!Boolean.TRUE.equals(refunded)) {
            VoucherOrder latest = orderMapper.selectById(orderId);
            if (latest != null && Integer.valueOf(6).equals(latest.getStatus())) {
                return orderService.detail(orderId);
            }
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "仅已支付订单可退款");
        }

        if (!ordinary) {
            releaseSeckill(order, userId);
        }
        log.info("订单退款完成 orderId={} voucherId={} ordinary={}",
                orderId, order.getVoucherId(), ordinary);
        return orderService.detail(orderId);
    }

    /**
     * 秒杀券释放 Redis 侧占位；失败只记录，DB 已退款，W2 演示不重试。
     */
    private void releaseSeckill(VoucherOrder order, Long userId) {
        try {
            List<String> keys = List.of(
                    "seckill:stock:" + order.getVoucherId(),
                    "seckill:pend:" + order.getVoucherId(),
                    "seckill:retry:" + order.getVoucherId(),
                    "seckill:order:meta:" + order.getId(),
                    "seckill:order:" + order.getVoucherId());
            redis.execute(RELEASE_SCRIPT, keys,
                    String.valueOf(userId),
                    String.valueOf(order.getId()),
                    String.valueOf(order.getVoucherId()));
        } catch (Exception e) {
            log.error("退款 Redis 释放失败，等待对账收敛 orderId={} voucherId={}",
                    order.getId(), order.getVoucherId(), e);
        }
    }
}