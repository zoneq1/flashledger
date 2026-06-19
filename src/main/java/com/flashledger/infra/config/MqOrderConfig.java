package com.flashledger.infra.config;

import com.flashledger.order.listener.OrderConsumer;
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
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 下单 MQ 配置：生产者、消费者；消费为同步批量落库，失败由 Broker 重投。
 * <p>测试与 W1 冒烟 profile 不启动真实 Broker 连接。</p>
 */
@Configuration
@EnableScheduling
@Profile("!test & !smoke")
public class MqOrderConfig {

    private static final Logger log = LoggerFactory.getLogger(MqOrderConfig.class);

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
            @Value("${flashledger.seckill.consumer-threads:20}") int consumerThreads,
            @Value("${flashledger.rocketmq.consume-batch-size:32}") int batchSize,
            @Value("${flashledger.rocketmq.max-reconsume-times:5}") int maxReconsumeTimes,
            OrderConsumer listener) throws MQClientException {
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(consumerGroup);
        consumer.setNamesrvAddr(nameServer);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
        consumer.setConsumeThreadMin(consumerThreads);
        consumer.setConsumeThreadMax(consumerThreads);
        consumer.setConsumeMessageBatchMaxSize(batchSize);
        consumer.setMaxReconsumeTimes(maxReconsumeTimes);
        consumer.subscribe(topic, tag);
        consumer.registerMessageListener(listener);
        consumer.start();
        log.info("MQ 消费配置生效：group={} topic={} tag={} batchSize={} maxReconsumeTimes={}",
                consumerGroup, topic, tag, batchSize, maxReconsumeTimes);
        return consumer;
    }
}