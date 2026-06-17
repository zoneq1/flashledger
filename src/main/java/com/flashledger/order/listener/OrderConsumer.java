package com.flashledger.order.listener;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.service.OrderBatchWriter;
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
 * 下单消息消费者：只负责解析并入队，落库交给 OrderBatchWriter。
 */
@Component
@Profile("!test & !smoke")
public class OrderConsumer implements MessageListenerConcurrently {

    private static final Logger log = LoggerFactory.getLogger(OrderConsumer.class);

    private final ObjectMapper objectMapper;
    private final OrderBatchWriter batchWriter;

    public OrderConsumer(ObjectMapper objectMapper, OrderBatchWriter batchWriter) {
        this.objectMapper = objectMapper;
        this.batchWriter = batchWriter;
    }

    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> messages,
                                                    ConsumeConcurrentlyContext context) {
        for (MessageExt message : messages) {
            try {
                OrderMessage order = objectMapper.readValue(message.getBody(), OrderMessage.class);
                batchWriter.submit(order);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return ConsumeConcurrentlyStatus.RECONSUME_LATER;
            } catch (Exception e) {
                // 坏消息不阻塞分区，记录后继续消费
                log.warn("下单消息解析失败 msgId={}", message.getMsgId(), e);
            }
        }
        return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    }
}