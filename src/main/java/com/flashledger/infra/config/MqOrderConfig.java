package com.flashledger.infra.config;

import com.flashledger.order.listener.OrderConsumer;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 下单 MQ 配置：生产者、消费者与批量落库定时任务。
 * <p>测试与 W1 冒烟 profile 不启动真实 Broker 连接。</p>
 */
@Configuration
@Profile("!test & !smoke")
@EnableScheduling
public class MqOrderConfig {

    @Bean(destroyMethod = "shutdown")
    public DefaultMQProducer orderMqProducer(
            @Value("${flashledger.rocketmq.name-server}") String nameServer,
            @Value("${flashledger.rocketmq.producer-group}") String producerGroup)
            throws MQClientException {
        DefaultMQProducer producer = new DefaultMQProducer(producerGroup);
        producer.setNamesrvAddr(nameServer);
        producer.setSendMsgTimeout(3000);
        producer.setRetryTimesWhenSendFailed(0);
        producer.start();
        return producer;
    }

    @Bean(destroyMethod = "shutdown")
    public DefaultMQPushConsumer orderMqConsumer(
            @Value("${flashledger.rocketmq.name-server}") String nameServer,
            @Value("${flashledger.rocketmq.consumer-group}") String consumerGroup,
            @Value("${flashledger.rocketmq.order-topic}") String topic,
            @Value("${flashledger.rocketmq.order-tag}") String tag,
            OrderConsumer listener) throws MQClientException {
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(consumerGroup);
        consumer.setNamesrvAddr(nameServer);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
        consumer.setConsumeThreadMin(20);
        consumer.setConsumeThreadMax(20);
        consumer.setConsumeMessageBatchMaxSize(1);
        consumer.setMaxReconsumeTimes(5);
        consumer.subscribe(topic, tag);
        consumer.registerMessageListener(listener);
        consumer.start();
        return consumer;
    }
}