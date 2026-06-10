package com.flashledger.infra.mq;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 冒烟消息监听器：只打印消费结果，不做任何业务处理。
 */
@Component
@Profile("smoke")
public class MqSmokeListener implements MessageListenerConcurrently {

    private static final Logger log = LoggerFactory.getLogger(MqSmokeListener.class);

    @Override
    public ConsumeConcurrentlyStatus consumeMessage(List<MessageExt> messages, ConsumeConcurrentlyContext context) {
        for (MessageExt message : messages) {
            log.info("[MQ-SMOKE] received msgId={} body={}",
                    message.getMsgId(), new String(message.getBody(), StandardCharsets.UTF_8));
        }
        return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    }
}