package com.flashledger.order.listener;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.infra.metrics.OrderMetrics;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.exception.TransientOrderException;
import com.flashledger.order.service.OrderBatchWriter;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 下单消息消费者：同步批量落库，瞬时故障返回 Broker 重投，超限进入 DLQ。
 */
@Component
public class OrderConsumer implements MessageListenerConcurrently {

    private static final Logger log = LoggerFactory.getLogger(OrderConsumer.class);

    private final ObjectMapper objectMapper;
    private final OrderBatchWriter batchWriter;
    private final OrderMetrics metrics;
    private final String topic;

    public OrderConsumer(ObjectMapper objectMapper,
                         OrderBatchWriter batchWriter,
                         OrderMetrics metrics,
                         @Value("${flashledger.rocketmq.order-topic}") String topic) {
        this.objectMapper = objectMapper;
        this.batchWriter = batchWriter;
        this.metrics = metrics;
        this.topic = topic;
    }

    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> messages,
                                                    ConsumeConcurrentlyContext context) {
        List<OrderMessage> orders = new ArrayList<>(messages.size());
        for (MessageExt message : messages) {
            try {
                orders.add(objectMapper.readValue(message.getBody(), OrderMessage.class));
            } catch (Exception e) {
                // 坏消息重投也不会成功，记录后 ACK，交对账/人工处理
                metrics.consumeFailed("parse");
                log.warn("下单消息解析失败，丢弃 msgId={}", message.getMsgId(), e);
            }
        }
        metrics.consumeBatch(topic, orders.size());
        if (orders.isEmpty()) {
            return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
        }
        try {
            batchWriter.writeBatch(orders);
            return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
        } catch (TransientOrderException e) {
            metrics.consumeFailed("transient");
            log.warn("订单落库瞬时失败，返回 Broker 重投 msgCount={}", orders.size(), e);
            return ConsumeConcurrentlyStatus.RECONSUME_LATER;
        } catch (Exception e) {
            // 未归类异常按瞬时故障处理，宁可重投进 DLQ，也不要静默丢单
            metrics.consumeFailed("unknown");
            log.error("订单落库未归类异常，返回 Broker 重投 msgCount={}", orders.size(), e);
            return ConsumeConcurrentlyStatus.RECONSUME_LATER;
        }
    }
}