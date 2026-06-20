package com.flashledger.infra.config;

import com.flashledger.order.listener.TimeoutConsumer;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * 超时取消消费者配置：独立消费组，订阅下单 topic 的 TIMEOUT tag。
 */
@Configuration
@Profile("!test & !smoke")
public class MqTimeoutConfig {

    private static final Logger log = LoggerFactory.getLogger(MqTimeoutConfig.class);

    @Bean(destroyMethod = "shutdown")
    public DefaultMQPushConsumer timeoutMqConsumer(
            @Value("${flashledger.rocketmq.name-server}") String nameServer,
            @Value("${flashledger.rocketmq.timeout-consumer-group:fl-timeout-consumer}") String group,
            @Value("${flashledger.rocketmq.order-topic}") String topic,
            @Value("${flashledger.rocketmq.timeout-tag:TIMEOUT}") String tag,
            @Value("${flashledger.rocketmq.max-reconsume-times:5}") int maxReconsumeTimes,
            TimeoutConsumer listener) throws MQClientException {
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(group);
        consumer.setNamesrvAddr(nameServer);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
        consumer.setMaxReconsumeTimes(maxReconsumeTimes);
        consumer.subscribe(topic, tag);
        consumer.registerMessageListener(listener);
        consumer.start();
        log.info("超时取消消费配置生效：group={} topic={} tag={}", group, topic, tag);
        return consumer;
    }
}