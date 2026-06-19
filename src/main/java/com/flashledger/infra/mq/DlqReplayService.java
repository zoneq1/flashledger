package com.flashledger.infra.mq;

import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.mapper.VoucherOrderMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 单条死信重放：先按 orderId 查库去重，再走正常下单生产者。
 * <p>查库或发送异常由调用方决定是否推进 DLQ 位点，本类不吞异常。</p>
 */
@Service
public class DlqReplayService {

    private static final Logger log = LoggerFactory.getLogger(DlqReplayService.class);

    private final VoucherOrderMapper orderMapper;
    private final OrderProducer orderProducer;

    public DlqReplayService(VoucherOrderMapper orderMapper, OrderProducer orderProducer) {
        this.orderMapper = orderMapper;
        this.orderProducer = orderProducer;
    }

    public Outcome replay(OrderMessage message) {
        if (message == null || message.orderId() == null) {
            return Outcome.FAILED;
        }
        VoucherOrder existing = orderMapper.selectById(message.orderId());
        if (existing != null) {
            log.info("死信重放跳过，订单已存在 orderId={}", message.orderId());
            return Outcome.SKIPPED;
        }
        boolean sent = orderProducer.send(message);
        if (sent) {
            log.info("死信重放已投递 orderId={}", message.orderId());
            return Outcome.REPLAYED;
        }
        log.error("死信重放投递失败 orderId={}", message.orderId());
        return Outcome.FAILED;
    }

    /**
     * 单条处理结果。
     */
    public enum Outcome {
        REPLAYED,
        SKIPPED,
        FAILED
    }
}