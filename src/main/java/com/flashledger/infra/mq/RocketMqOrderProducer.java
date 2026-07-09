package com.flashledger.infra.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.infra.metrics.OrderMetrics;
import com.flashledger.order.dto.OrderMessage;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * RocketMQ 下单消息发送实现：同步发送，失败只记录，不阻塞秒杀响应。
 */
@Component
@Profile("!test & !smoke")
public class RocketMqOrderProducer implements OrderProducer {

    private static final Logger log = LoggerFactory.getLogger(RocketMqOrderProducer.class);

    private final org.apache.rocketmq.client.producer.DefaultMQProducer producer;
    private final ObjectMapper objectMapper;
    private final String topic;
    private final String tag;
    private final OrderMetrics metrics;

    public RocketMqOrderProducer(@Qualifier("orderMqProducer")
                                 org.apache.rocketmq.client.producer.DefaultMQProducer producer,
                                 ObjectMapper objectMapper,
                                 OrderMetrics metrics,
                                 @Value("${flashledger.rocketmq.order-topic}") String topic,
                                 @Value("${flashledger.rocketmq.order-tag}") String tag) {
        this.producer = producer;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.topic = topic;
        this.tag = tag;
    }

    @Override
    public boolean send(OrderMessage message) {
        try {
            Message mqMessage = new Message(
                    topic,
                    tag,
                    String.valueOf(message.orderId()),
                    objectMapper.writeValueAsBytes(message));
            SendResult result = producer.send(mqMessage);
            boolean ok = result != null && result.getSendStatus() == SendStatus.SEND_OK;
            if (!ok) {
                metrics.mqSendFailed(topic);
                log.warn("下单消息未确认 orderId={} result={}", message.orderId(), result);
            }
            return ok;
        } catch (Exception e) {
            metrics.mqSendFailed(topic);
            log.error("下单消息发送失败 orderId={}", message.orderId(), e);
            return false;
        }
    }
}