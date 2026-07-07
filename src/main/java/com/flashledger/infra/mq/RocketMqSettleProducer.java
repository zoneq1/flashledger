package com.flashledger.infra.mq;

import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * RocketMQ 结算事件发送实现：同步发送，按 shopId 哈希选择队列保证同商户有序。
 * 失败只记录并返回 false，由本地消息表重试。
 */
@Component
@Profile("!test & !smoke")
public class RocketMqSettleProducer implements SettleProducer {

    private static final Logger log = LoggerFactory.getLogger(RocketMqSettleProducer.class);

    private final DefaultMQProducer producer;
    private final String topic;
    private final String tag;

    public RocketMqSettleProducer(@Qualifier("settleMqProducer") DefaultMQProducer producer,
                                  @Value("${flashledger.rocketmq.settle-topic}") String topic,
                                  @Value("${flashledger.rocketmq.settle-tag}") String tag) {
        this.producer = producer;
        this.topic = topic;
        this.tag = tag;
    }

    @Override
    public boolean send(Long shopId, Long orderId, String payload) {
        try {
            Message message = new Message(topic, tag, String.valueOf(orderId),
                    payload.getBytes(StandardCharsets.UTF_8));
            SendResult result = producer.send(message, (mqs, msg, arg) -> {
                long shop = (Long) arg;
                int index = (int) Math.floorMod(shop, (long) mqs.size());
                return mqs.get(index);
            }, shopId);
            boolean ok = result != null && result.getSendStatus() == SendStatus.SEND_OK;
            if (!ok) {
                log.warn("结算事件未确认 shopId={} orderId={} result={}", shopId, orderId, result);
            }
            return ok;
        } catch (Exception e) {
            log.error("结算事件发送失败 shopId={} orderId={}", shopId, orderId, e);
            return false;
        }
    }
}
