package com.flashledger.infra.mq;

import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * MQ 冒烟专用配置：只 smoke profile 生效，正常启动不会连接 RocketMQ。
 */
@Configuration
@Profile("smoke")
public class MqSmokeConfig {

    /**
     * 冒烟生产者：发送超时 3 秒，失败不重试，避免脚本等待过久。
     */
    @Bean(destroyMethod = "shutdown")
    public DefaultMQProducer mqSmokeProducer(
            @Value("${rocketmq.name-server}") String nameServer,
            @Value("${rocketmq.producer.group}") String producerGroup) throws MQClientException {
        DefaultMQProducer producer = new DefaultMQProducer(producerGroup);
        producer.setNamesrvAddr(nameServer);
        producer.setSendMsgTimeout(3000);
        producer.setRetryTimesWhenSendFailed(0);
        producer.start();
        return producer;
    }

    /**
     * 冒烟消费者：从最早位点开始，避免消费者尚未分配队列时消息被 last offset 跳过。
     */
    @Bean(destroyMethod = "shutdown")
    public DefaultMQPushConsumer mqSmokeConsumer(
            @Value("${rocketmq.name-server}") String nameServer,
            @Value("${rocketmq.consumer.group}") String consumerGroup,
            @Value("${rocketmq.topic}") String topic,
            @Value("${rocketmq.tag}") String tag,
            MessageListenerConcurrently listener) throws MQClientException {
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(consumerGroup);
        consumer.setNamesrvAddr(nameServer);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
        consumer.subscribe(topic, tag);
        consumer.registerMessageListener(listener);
        consumer.start();
        return consumer;
    }
}