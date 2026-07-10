package com.flashledger.infra.config;

import com.flashledger.settle.listener.SettleConsumer;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * 结算事件 MQ 配置：按 shopId 选择队列的生产者，以及 SETTLE 顺序消费者。
 */
@Configuration
@Profile("!test & !smoke")
public class MqSettleConfig {

    private static final Logger log = LoggerFactory.getLogger(MqSettleConfig.class);

    @Bean(name = "settleMqProducer", destroyMethod = "shutdown")
    public DefaultMQProducer settleMqProducer(
            @Value("${flashledger.rocketmq.name-server}") String nameServer,
            @Value("${flashledger.rocketmq.settle-producer-group}") String producerGroup)
            throws MQClientException {
        DefaultMQProducer producer = new DefaultMQProducer(producerGroup);
        producer.setNamesrvAddr(nameServer);
        producer.setSendMsgTimeout(3000);
        producer.setRetryTimesWhenSendFailed(0);
        producer.start();
        return producer;
    }

    /**
     * SETTLE 顺序消费者：注册 MessageListenerOrderly，单次只消费一条消息。
     */
    @Bean(destroyMethod = "shutdown")
    public DefaultMQPushConsumer settleMqConsumer(
            @Value("${flashledger.rocketmq.name-server}") String nameServer,
            @Value("${flashledger.rocketmq.settle-consumer-group:fl-settle-consumer}") String consumerGroup,
            @Value("${flashledger.rocketmq.settle-topic}") String topic,
            @Value("${flashledger.rocketmq.settle-tag}") String tag,
            @Value("${flashledger.rocketmq.settle-consumer-threads:4}") int consumerThreads,
            @Value("${flashledger.rocketmq.max-reconsume-times:5}") int maxReconsumeTimes,
            SettleConsumer listener) throws MQClientException {
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(consumerGroup);
        consumer.setNamesrvAddr(nameServer);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
        consumer.setConsumeThreadMin(consumerThreads);
        consumer.setConsumeThreadMax(consumerThreads);
        consumer.setConsumeMessageBatchMaxSize(1);
        consumer.setMaxReconsumeTimes(maxReconsumeTimes);
        consumer.subscribe(topic, tag);
        consumer.registerMessageListener(listener);
        consumer.start();
        log.info("结算 MQ 顺序消费配置生效：group={} topic={} tag={} threads={} maxReconsumeTimes={}",
                consumerGroup, topic, tag, consumerThreads, maxReconsumeTimes);
        return consumer;
    }
}
