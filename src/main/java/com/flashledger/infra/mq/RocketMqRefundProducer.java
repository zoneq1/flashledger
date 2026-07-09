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
 * RocketMQ 退款事件发送实现：同步发送，消息 key 为 refundId。
 * 失败只记录并返回 false，由本地消息表退避重试。
 */
@Component
@Profile("!test & !smoke")
public class RocketMqRefundProducer implements RefundProducer {

    private static final Logger log = LoggerFactory.getLogger(RocketMqRefundProducer.class);

    private final DefaultMQProducer producer;
    private final String topic;
    private final String tag;

    public RocketMqRefundProducer(@Qualifier("refundMqProducer") DefaultMQProducer producer,
                                  @Value("${flashledger.rocketmq.refund-topic}") String topic,
                                  @Value("${flashledger.rocketmq.refund-tag}") String tag) {
        this.producer = producer;
        this.topic = topic;
        this.tag = tag;
    }

    @Override
    public boolean send(Long refundId, String payload) {
        try {
            Message message = new Message(topic, tag, String.valueOf(refundId),
                    payload.getBytes(StandardCharsets.UTF_8));
            SendResult result = producer.send(message);
            boolean ok = result != null && result.getSendStatus() == SendStatus.SEND_OK;
            if (!ok) {
                log.warn("退款事件未确认 refundId={} result={}", refundId, result);
            }
            return ok;
        } catch (Exception e) {
            log.error("退款事件发送失败 refundId={}", refundId, e);
            return false;
        }
    }
}
