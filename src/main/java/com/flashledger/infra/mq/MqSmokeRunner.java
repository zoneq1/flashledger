package com.flashledger.infra.mq;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.common.message.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 冒烟消息发送器：应用启动后发送一条消息，消费结果由 MqSmokeListener 打印。
 */
@Component
@Profile("smoke")
public class MqSmokeRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(MqSmokeRunner.class);

    private final DefaultMQProducer producer;
    private final String topic;
    private final String tag;

    public MqSmokeRunner(DefaultMQProducer producer,
                         @Value("${rocketmq.topic}") String topic,
                         @Value("${rocketmq.tag}") String tag) {
        this.producer = producer;
        this.topic = topic;
        this.tag = tag;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        String key = "smoke-" + UUID.randomUUID();
        Message message = new Message(topic, tag, key, "hello-flashledger".getBytes(StandardCharsets.UTF_8));
        SendResult result = producer.send(message);
        log.info("[MQ-SMOKE] sent msgId={} key={} status={}", result.getMsgId(), key, result.getSendStatus());
    }
}