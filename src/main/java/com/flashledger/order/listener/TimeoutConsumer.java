package com.flashledger.order.listener;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.order.dto.TimeoutMessage;
import com.flashledger.order.service.TimeoutService;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 超时取消消费者：DB 订单不存在时重投，进入死信后由 DlqReplayer 人工处理。
 */
@Component
@Profile("!test & !smoke")
public class TimeoutConsumer implements MessageListenerConcurrently {

    private static final Logger log = LoggerFactory.getLogger(TimeoutConsumer.class);

    private final ObjectMapper objectMapper;
    private final TimeoutService timeoutService;

    public TimeoutConsumer(ObjectMapper objectMapper, TimeoutService timeoutService) {
        this.objectMapper = objectMapper;
        this.timeoutService = timeoutService;
    }

    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> messages,
                                                    ConsumeConcurrentlyContext context) {
        for (MessageExt message : messages) {
            TimeoutMessage timeoutMessage;
            try {
                timeoutMessage = objectMapper.readValue(message.getBody(), TimeoutMessage.class);
            } catch (Exception e) {
                log.warn("超时消息解析失败，跳过 msgId={}", message.getMsgId(), e);
                continue;
            }

            try {
                TimeoutService.CancelOutcome outcome = timeoutService.cancel(timeoutMessage.orderId());
                switch (outcome) {
                    case CANCELED, ALREADY_CANCELED -> log.info(
                            "超时消息处理完成 orderId={} outcome={}", timeoutMessage.orderId(), outcome);
                    case NOT_CANCELABLE -> log.info(
                            "订单状态不可取消，忽略 orderId={}", timeoutMessage.orderId());
                    case MISSING -> {
                        log.warn("订单不存在，稍后重投 orderId={}", timeoutMessage.orderId());
                        return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                    }
                }
            } catch (Exception e) {
                log.error("超时取消失败，稍后重投 orderId={}", timeoutMessage.orderId(), e);
                return ConsumeConcurrentlyStatus.RECONSUME_LATER;
            }
        }
        return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    }
}