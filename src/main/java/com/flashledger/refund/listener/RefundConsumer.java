package com.flashledger.refund.listener;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.refund.dto.RefundMessage;
import com.flashledger.refund.service.RefundExecuteService;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 退款消息消费者：调网关并回补退款单；失败返回 Broker 重投，最后一次仍失败则退款单转失败待人工。
 */
@Component
public class RefundConsumer implements MessageListenerConcurrently {

    private static final Logger log = LoggerFactory.getLogger(RefundConsumer.class);

    private final ObjectMapper objectMapper;
    private final RefundExecuteService executeService;
    private final int maxReconsumeTimes;

    public RefundConsumer(ObjectMapper objectMapper,
                          RefundExecuteService executeService,
                          @Value("${flashledger.rocketmq.max-reconsume-times:5}") int maxReconsumeTimes) {
        this.objectMapper = objectMapper;
        this.executeService = executeService;
        this.maxReconsumeTimes = maxReconsumeTimes;
    }

    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> messages,
                                                    ConsumeConcurrentlyContext context) {
        for (MessageExt message : messages) {
            RefundMessage refundMessage;
            try {
                refundMessage = objectMapper.readValue(message.getBody(), RefundMessage.class);
            } catch (Exception e) {
                // 坏消息重投也不会成功，记录后 ACK，交对账/人工处理
                log.warn("退款消息解析失败，丢弃 msgId={}", message.getMsgId(), e);
                continue;
            }
            if (refundMessage.refundId() == null) {
                log.warn("退款消息缺少 refundId，丢弃 msgId={}", message.getMsgId());
                continue;
            }
            try {
                executeService.execute(refundMessage);
            } catch (Exception e) {
                boolean terminal = message.getReconsumeTimes() >= maxReconsumeTimes;
                executeService.recordFailure(refundMessage.refundId(), e.getMessage(), terminal);
                log.warn("退款消费失败，返回 Broker 重投 msgId={} refundId={} reconsumeTimes={} terminal={}",
                        message.getMsgId(), refundMessage.refundId(),
                        message.getReconsumeTimes(), terminal, e);
                return ConsumeConcurrentlyStatus.RECONSUME_LATER;
            }
        }
        return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    }
}
