package com.flashledger.infra.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.infra.mq.RefundProducer;
import com.flashledger.infra.mq.SettleProducer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 本地消息投递器：每 2s 扫描到期消息并投递。
 * <p>处理 SETTLE 与 REFUND；STOCK_BACK 由扫描 SQL 排除，仅供运营核对。</p>
 */
@Component
@Profile("!test & !smoke")
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private static final String BIZ_TYPE_SETTLE = "SETTLE";
    private static final String BIZ_TYPE_REFUND = "REFUND";
    private static final int BATCH_SIZE = 100;
    private static final int MAX_RETRY = 5;
    /**
     * 重试退避：1s、5s、30s、2m、10m；retry_count 达到 5 次置 status=2。
     */
    private static final long[] BACKOFF_SECONDS = {1, 5, 30, 120, 600};

    private final OutboxMessageMapper outboxMessageMapper;
    private final SettleProducer settleProducer;
    private final RefundProducer refundProducer;
    private final ObjectMapper objectMapper;

    public OutboxPublisher(OutboxMessageMapper outboxMessageMapper,
                           SettleProducer settleProducer,
                           RefundProducer refundProducer,
                           ObjectMapper objectMapper) {
        this.outboxMessageMapper = outboxMessageMapper;
        this.settleProducer = settleProducer;
        this.refundProducer = refundProducer;
        this.objectMapper = objectMapper;
    }

    /**
     * 定时轮询入口；单轮异常不中断后续调度。
     */
    @Scheduled(fixedDelay = 2000)
    public void poll() {
        try {
            flushOnce();
        } catch (Exception e) {
            log.error("本地消息投递轮询异常", e);
        }
    }

    /**
     * 执行一轮到期消息投递，供定时任务与测试直接调用。
     */
    public void flushOnce() {
        List<OutboxMessage> due = outboxMessageMapper.selectDue(LocalDateTime.now(), BATCH_SIZE);
        for (OutboxMessage message : due) {
            if (!BIZ_TYPE_SETTLE.equals(message.getBizType())
                    && !BIZ_TYPE_REFUND.equals(message.getBizType())) {
                // 其它类型暂不投递，跳过且不改变其状态
                continue;
            }
            try {
                if (BIZ_TYPE_SETTLE.equals(message.getBizType())) {
                    deliverSettle(message);
                } else {
                    deliverRefund(message);
                }
                outboxMessageMapper.markSent(message.getId());
            } catch (Exception e) {
                handleFailure(message, e);
            }
        }
    }

    private void deliverRefund(OutboxMessage message) {
        Long refundId = Long.valueOf(message.getBizId());
        boolean ok = refundProducer.send(refundId, message.getPayload());
        if (!ok) {
            throw new IllegalStateException("Broker 未确认");
        }
    }

    private void deliverSettle(OutboxMessage message) throws Exception {
        JsonNode payload = objectMapper.readTree(message.getPayload());
        JsonNode shopNode = payload.path("shopId");
        if (!shopNode.canConvertToLong()) {
            throw new IllegalStateException("SETTLE 消息缺少 shopId");
        }
        Long orderId = Long.valueOf(message.getBizId());
        boolean ok = settleProducer.send(shopNode.asLong(), orderId, message.getPayload());
        if (!ok) {
            throw new IllegalStateException("Broker 未确认");
        }
    }

    private void handleFailure(OutboxMessage message, Exception e) {
        int retryCount = (message.getRetryCount() == null ? 0 : message.getRetryCount()) + 1;
        if (retryCount >= MAX_RETRY) {
            outboxMessageMapper.markRetry(message.getId(), retryCount, LocalDateTime.now(), 2);
            log.error("本地消息投递失败达到上限，转失败待人工 id={} bizType={} bizId={} retryCount={}",
                    message.getId(), message.getBizType(), message.getBizId(), retryCount, e);
            return;
        }
        long delaySeconds = BACKOFF_SECONDS[Math.min(retryCount - 1, BACKOFF_SECONDS.length - 1)];
        outboxMessageMapper.markRetry(message.getId(), retryCount,
                LocalDateTime.now().plusSeconds(delaySeconds), 0);
        log.warn("本地消息投递失败，稍后重试 id={} bizType={} bizId={} retryCount={} delaySeconds={}",
                message.getId(), message.getBizType(), message.getBizId(), retryCount, delaySeconds, e);
    }
}
