package com.flashledger.refund.service;

import com.flashledger.order.mapper.VoucherOrderMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 过期券自动退款：扫描已支付未核销且券已过期的订单，复用异步退款链路。
 */
@Service
public class RefundExpireService {

    private static final Logger log = LoggerFactory.getLogger(RefundExpireService.class);

    private static final String SYSTEM_REFUND_REASON = "券已过期自动退款";

    private final VoucherOrderMapper orderMapper;
    private final RefundService refundService;
    private final int batchLimit;

    public RefundExpireService(VoucherOrderMapper orderMapper,
                               RefundService refundService,
                               @Value("${flashledger.refund.expire-scan.batch-limit:200}") int batchLimit) {
        this.orderMapper = orderMapper;
        this.refundService = refundService;
        this.batchLimit = batchLimit;
    }

    /**
     * 扫描并逐条触发退款；单条失败只记录日志，不阻塞本轮其余订单。
     *
     * @return 本轮处理成功的订单数（含已有退款单的幂等返回）
     */
    public int expireRefund() {
        List<Long> orderIds = orderMapper.selectExpiredPaidOrderIds(LocalDateTime.now(), batchLimit);
        int processed = 0;
        for (Long orderId : orderIds) {
            try {
                refundService.refundBySystem(orderId, SYSTEM_REFUND_REASON);
                processed++;
            } catch (Exception e) {
                log.warn("过期券自动退款失败 orderId={}", orderId, e);
            }
        }
        return processed;
    }
}
