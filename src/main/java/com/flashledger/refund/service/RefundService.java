package com.flashledger.refund.service;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.outbox.OutboxService;
import com.flashledger.infra.redis.RedisIdWorker;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.refund.domain.RefundOrder;
import com.flashledger.refund.dto.RefundCreateVO;
import com.flashledger.refund.dto.RefundMessage;
import com.flashledger.refund.mapper.RefundOrderMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;

/**
 * 退款申请：事务内写退款单、订单置为退款中、REFUND 本地消息，随后由投递器与消费者异步执行退款。
 * <p>用户主动退款允许已支付/已核销订单；过期券自动退款仅允许已支付订单，避免覆盖已核销事实。</p>
 */
@Service
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);

    private static final String BIZ_TYPE_REFUND = "REFUND";
    private static final String STATUS_PROCESSING = "PROCESSING";
    private static final String STATUS_REFUNDED = "REFUNDED";

    private final VoucherOrderMapper orderMapper;
    private final RefundOrderMapper refundOrderMapper;
    private final RedisIdWorker idWorker;
    private final OutboxService outboxService;
    private final TransactionTemplate transactionTemplate;

    public RefundService(VoucherOrderMapper orderMapper,
                         RefundOrderMapper refundOrderMapper,
                         RedisIdWorker idWorker,
                         OutboxService outboxService,
                         TransactionTemplate transactionTemplate) {
        this.orderMapper = orderMapper;
        this.refundOrderMapper = refundOrderMapper;
        this.idWorker = idWorker;
        this.outboxService = outboxService;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 用户申请退款：已存在退款单时幂等返回同一 refundId；否则在当前事务内创建。
     */
    public RefundCreateVO refund(Long orderId, String reason) {
        Long userId = AuthContext.getUserId();
        VoucherOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        if (!userId.equals(order.getUserId())) {
            throw new BizException(ResultCode.FORBIDDEN);
        }
        return createOrReturn(order, reason, false);
    }

    /**
     * 系统自动退款（如券过期）：不依赖登录用户，仅处理已支付订单。
     * <p>已有退款单时幂等返回，不重试人工放弃等终态退款单。</p>
     */
    public RefundCreateVO refundBySystem(Long orderId, String reason) {
        VoucherOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        return createOrReturn(order, reason, true);
    }

    private RefundCreateVO createOrReturn(VoucherOrder order, String reason, boolean system) {
        Long orderId = order.getId();
        RefundOrder existing = refundOrderMapper.selectByOrderId(orderId);
        if (existing != null) {
            return toVO(existing);
        }

        Integer status = order.getStatus();
        boolean allowed = system
                ? Integer.valueOf(2).equals(status)
                : Integer.valueOf(2).equals(status) || Integer.valueOf(3).equals(status);
        if (!allowed) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED,
                    system ? "仅已支付订单可自动退款" : "仅已支付或已核销订单可退款");
        }

        long refundId = idWorker.nextId();
        LocalDateTime now = LocalDateTime.now();
        String normalizedReason = reason == null || reason.isBlank() ? null : reason.trim();
        RefundMessage message = new RefundMessage(
                refundId, orderId, order.getUserId(), order.getVoucherId(), order.getAmount(), normalizedReason);

        try {
            return transactionTemplate.execute(tx -> {
                RefundOrder refund = new RefundOrder();
                refund.setId(refundId);
                refund.setOrderId(orderId);
                refund.setUserId(order.getUserId());
                refund.setAmount(order.getAmount());
                refund.setStatus(0);
                refund.setRetryCount(0);
                refund.setStockBacked(0);
                refund.setCreateTime(now);
                refundOrderMapper.insert(refund);

                int rows = system
                        ? orderMapper.markExpiredRefunding(orderId, order.getUserId())
                        : orderMapper.markRefunding(orderId, order.getUserId());
                if (rows == 0) {
                    throw new BizException(ResultCode.STATUS_NOT_ALLOWED,
                            system ? "仅已支付订单可自动退款" : "仅已支付或已核销订单可退款");
                }
                outboxService.save(BIZ_TYPE_REFUND, String.valueOf(refundId), message);
                return new RefundCreateVO(refundId, STATUS_PROCESSING);
            });
        } catch (DuplicateKeyException e) {
            // 并发重复申请：uk_order 保证只落一条退款单，返回已有退款单
            RefundOrder duplicated = refundOrderMapper.selectByOrderId(orderId);
            if (duplicated == null) {
                throw e;
            }
            log.info("重复退款申请命中已有退款单 orderId={} refundId={}", orderId, duplicated.getId());
            return toVO(duplicated);
        }
    }

    private RefundCreateVO toVO(RefundOrder refund) {
        String status = Integer.valueOf(1).equals(refund.getStatus()) ? STATUS_REFUNDED : STATUS_PROCESSING;
        return new RefundCreateVO(refund.getId(), status);
    }
}
