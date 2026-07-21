package com.flashledger.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.mq.TimeoutProducer;
import com.flashledger.infra.redis.RedisIdWorker;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.dto.OrderCreateVO;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.user.service.PurchaseGuard;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;

/**
 * 普通券下单：DB 库存扣减 + 订单插入 + 延时取消消息，不经过 Redis 预扣与下单 MQ。
 */
@Service
public class OrdinaryOrderService {

    private static final Logger log = LoggerFactory.getLogger(OrdinaryOrderService.class);

    private final VoucherMapper voucherMapper;
    private final VoucherOrderMapper orderMapper;
    private final RedisIdWorker idWorker;
    private final TimeoutProducer timeoutProducer;
    private final TransactionTemplate transactionTemplate;
    private final PurchaseGuard purchaseGuard;

    public OrdinaryOrderService(VoucherMapper voucherMapper,
                                VoucherOrderMapper orderMapper,
                                RedisIdWorker idWorker,
                                TimeoutProducer timeoutProducer,
                                TransactionTemplate transactionTemplate,
                                PurchaseGuard purchaseGuard) {
        this.voucherMapper = voucherMapper;
        this.orderMapper = orderMapper;
        this.idWorker = idWorker;
        this.timeoutProducer = timeoutProducer;
        this.transactionTemplate = transactionTemplate;
        this.purchaseGuard = purchaseGuard;
    }

    /**
     * 普通券下单；同一用户/券已有活跃订单时幂等返回原单。
     */
    public OrderCreateVO create(Long voucherId) {
        Long userId = AuthContext.getUserId();
        purchaseGuard.requirePurchaser(userId);
        Voucher voucher = requireOrdinaryVoucher(voucherId);

        VoucherOrder existing = findActive(userId, voucherId);
        if (existing != null) {
            return new OrderCreateVO(String.valueOf(existing.getId()), "PENDING", true);
        }

        LocalDateTime now = LocalDateTime.now();
        VoucherOrder created;
        try {
            created = transactionTemplate.execute(status -> {
                int rows = voucherMapper.decreaseStock(voucherId, now);
                if (rows == 0) {
                    throw new BizException(ResultCode.STOCK_EXHAUSTED);
                }
                VoucherOrder order = new VoucherOrder();
                order.setId(idWorker.nextId());
                order.setUserId(userId);
                order.setVoucherId(voucherId);
                order.setAmount(voucher.getPayValue());
                order.setStatus(1);
                order.setCreateTime(now);
                orderMapper.insert(order);
                return order;
            });
        } catch (DuplicateKeyException e) {
            VoucherOrder raced = findActive(userId, voucherId);
            if (raced != null) {
                return new OrderCreateVO(String.valueOf(raced.getId()), "PENDING", true);
            }
            throw e;
        }

        if (created == null) {
            throw new BizException(ResultCode.SYSTEM_ERROR, "普通券下单失败");
        }
        try {
            timeoutProducer.send(created.getId());
        } catch (Exception e) {
            log.error("普通券超时取消消息发送失败 orderId={}", created.getId(), e);
        }
        return new OrderCreateVO(String.valueOf(created.getId()), "PENDING", false);
    }

    private Voucher requireOrdinaryVoucher(Long voucherId) {
        Voucher voucher = voucherMapper.selectById(voucherId);
        if (voucher == null) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        if (!Integer.valueOf(0).equals(voucher.getType())) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "该券不是普通券");
        }
        if (!Integer.valueOf(1).equals(voucher.getStatus())) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "券已下架");
        }
        LocalDateTime now = LocalDateTime.now();
        if (voucher.getBeginTime() == null || voucher.getEndTime() == null
                || now.isBefore(voucher.getBeginTime()) || !now.isBefore(voucher.getEndTime())) {
            throw new BizException(ResultCode.STOCK_EXHAUSTED, "普通券不在可用时间内");
        }
        return voucher;
    }

    private VoucherOrder findActive(Long userId, Long voucherId) {
        return orderMapper.selectOne(new LambdaQueryWrapper<VoucherOrder>()
                .eq(VoucherOrder::getUserId, userId)
                .eq(VoucherOrder::getVoucherId, voucherId)
                .in(VoucherOrder::getStatus, 1, 2, 3, 5)
                .last("LIMIT 1"));
    }
}