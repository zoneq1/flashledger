package com.flashledger.infra.mq;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.infra.metrics.OrderMetrics;
import com.flashledger.order.dto.TimeoutMessage;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * RocketMQ 超时取消消息发送实现：按固定延时投递，失败只记录，由扫描兜底。
 */
@Component
@Profile("!test & !smoke")
public class RocketMqTimeoutProducer implements TimeoutProducer {

    private static final Logger log = LoggerFactory.getLogger(RocketMqTimeoutProducer.class);

    private final org.apache.rocketmq.client.producer.DefaultMQProducer producer;
    private final ObjectMapper objectMapper;
    private final String topic;
    private final String tag;
    private final long delayMs;
    private final OrderMetrics metrics;

    public RocketMqTimeoutProducer(@Qualifier("orderMqProducer") org.apache.rocketmq.client.producer.DefaultMQProducer producer,
                                   ObjectMapper objectMapper,
                                   OrderMetrics metrics,
                                   @Value("${flashledger.rocketmq.order-topic}") String topic,
                                   @Value("${flashledger.rocketmq.timeout-tag:TIMEOUT}") String tag,
                                   @Value("${flashledger.timeout.delay-ms:1800000}") long delayMs) {
        this.producer = producer;
        this.objectMapper = objectMapper;
        this.metrics = metrics;
        this.topic = topic;
        this.tag = tag;
        this.delayMs = delayMs;
    }

    @Override
    public boolean send(Long orderId) {
        try {
            Message message = new Message(
                    topic,
                    tag,
                    String.valueOf(orderId),
                    objectMapper.writeValueAsBytes(new TimeoutMessage(orderId)));
            message.setDeliverTimeMs(System.currentTimeMillis() + delayMs);
            SendResult result = producer.send(message);
            boolean ok = result != null && result.getSendStatus() == SendStatus.SEND_OK;
            if (!ok) {
                metrics.mqSendFailed(topic);
                log.warn("超时取消消息未确认 orderId={} result={}", orderId, result);
            }
            return ok;
        } catch (Exception e) {
            metrics.mqSendFailed(topic);
            log.error("超时取消消息发送失败 orderId={}", orderId, e);
            return false;
        }
    }
}