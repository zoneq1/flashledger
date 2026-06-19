package com.flashledger.infra.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.order.dto.OrderMessage;
import org.apache.rocketmq.client.consumer.DefaultMQPullConsumer;
import org.apache.rocketmq.client.consumer.PullResult;
import org.apache.rocketmq.client.consumer.PullStatus;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.common.message.MessageQueue;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 死信手动重放器：一次性拉起 PullConsumer，扫描 %DLQ%fl-order-consumer。
 * <p>只有成功或幂等跳过的消息才推进位点；发送失败时保留位点，下次重放继续。</p>
 */
@Component
@Profile("!test & !smoke")
public class DlqReplayer {

    private static final Logger log = LoggerFactory.getLogger(DlqReplayer.class);
    private static final int MAX_LIMIT = 500;
    private static final int PULL_BATCH = 32;

    private final ObjectMapper objectMapper;
    private final DlqReplayService replayService;
    private final String nameServer;
    private final String dlqTopic;
    private final String consumerGroup;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public DlqReplayer(ObjectMapper objectMapper,
                       DlqReplayService replayService,
                       @Value("${flashledger.rocketmq.name-server}") String nameServer,
                       @Value("${flashledger.rocketmq.dlq-topic}") String dlqTopic,
                       @Value("${flashledger.rocketmq.dlq-consumer-group}") String consumerGroup) {
        this.objectMapper = objectMapper;
        this.replayService = replayService;
        this.nameServer = nameServer;
        this.dlqTopic = dlqTopic;
        this.consumerGroup = consumerGroup;
    }

    public DlqReplayResult replay(int limit) {
        int capped = Math.max(1, Math.min(limit, MAX_LIMIT));
        if (!running.compareAndSet(false, true)) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "已有死信重放任务在执行");
        }

        int scanned = 0;
        int replayed = 0;
        int skipped = 0;
        int failed = 0;
        int invalid = 0;
        DefaultMQPullConsumer consumer = new DefaultMQPullConsumer(consumerGroup);
        consumer.setNamesrvAddr(nameServer);
        consumer.setConsumerPullTimeoutMillis(3000);
        consumer.setInstanceName("dlq-replayer");

        try {
            consumer.start();
            Set<MessageQueue> queues;
            try {
                queues = consumer.fetchSubscribeMessageQueues(dlqTopic);
            } catch (MQClientException e) {
                // DLQ 尚未产生消息时 Broker 没有该 topic 的路由，按空结果返回
                log.info("DLQ topic 暂无路由，按 0 条处理 topic={}", dlqTopic);
                return new DlqReplayResult(dlqTopic, 0, 0, 0, 0, 0);
            }
            if (queues == null || queues.isEmpty()) {
                return new DlqReplayResult(dlqTopic, 0, 0, 0, 0, 0);
            }

            boolean aborted = false;
            for (MessageQueue queue : queues) {
                long offset = consumer.fetchConsumeOffset(queue, false);
                if (offset < 0) {
                    offset = consumer.minOffset(queue);
                }
                while (scanned < capped) {
                    int pullSize = Math.min(PULL_BATCH, capped - scanned);
                    PullResult result = consumer.pull(queue, "*", offset, pullSize);
                    if (result.getPullStatus() == PullStatus.FOUND) {
                        boolean batchFailed = false;
                        for (MessageExt message : result.getMsgFoundList()) {
                            scanned++;
                            OrderMessage orderMessage;
                            try {
                                orderMessage = objectMapper.readValue(message.getBody(), OrderMessage.class);
                            } catch (Exception e) {
                                invalid++;
                                log.warn("死信消息解析失败，跳过 msgId={}", message.getMsgId(), e);
                                continue;
                            }
                            try {
                                DlqReplayService.Outcome outcome = replayService.replay(orderMessage);
                                switch (outcome) {
                                    case REPLAYED -> replayed++;
                                    case SKIPPED -> skipped++;
                                    case FAILED -> {
                                        failed++;
                                        batchFailed = true;
                                    }
                                }
                            } catch (Exception e) {
                                failed++;
                                batchFailed = true;
                                log.error("死信重放异常，停止推进该队列 orderId={}",
                                        orderMessage.orderId(), e);
                            }
                            if (batchFailed) {
                                break;
                            }
                        }
                        if (batchFailed) {
                            aborted = true;
                            break;
                        }
                        offset = result.getNextBeginOffset();
                        consumer.updateConsumeOffset(queue, offset);
                        // PullConsumer 的 updateConsumeOffset 只改本地，必须显式持久化到位点存储
                        consumer.getOffsetStore().persist(queue);
                    } else if (result.getPullStatus() == PullStatus.NO_NEW_MSG
                            || result.getPullStatus() == PullStatus.NO_MATCHED_MSG) {
                        break;
                    } else {
                        log.warn("DLQ 位点非法，停止该队列 queue={} offset={}", queue, offset);
                        break;
                    }
                }
                if (aborted || scanned >= capped) {
                    break;
                }
            }
        } catch (Exception e) {
            log.error("死信重放失败 topic={}", dlqTopic, e);
            throw new BizException(ResultCode.DEPENDENCY_UNAVAILABLE, "死信重放失败: " + e.getMessage());
        } finally {
            consumer.shutdown();
            running.set(false);
        }

        return new DlqReplayResult(dlqTopic, scanned, replayed, skipped, failed, invalid);
    }
}