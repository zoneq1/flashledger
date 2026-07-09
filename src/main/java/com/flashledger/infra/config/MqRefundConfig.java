package com.flashledger.infra.config;

import com.flashledger.refund.listener.RefundConsumer;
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
 * 退款事件 MQ 配置：生产者与并发消费者；测试与 W1 冒烟 profile 不启动真实 Broker 连接。
 */
@Configuration
@Profile("!test & !smoke")
public class MqRefundConfig {

    private static final Logger log = LoggerFactory.getLogger(MqRefundConfig.class);

    @Bean(name = "refundMqProducer", destroyMethod = "shutdown")
    public DefaultMQProducer refundMqProducer(
            @Value("${flashledger.rocketmq.name-server}") String nameServer,
            @Value("${flashledger.rocketmq.refund-producer-group}") String producerGroup)
            throws MQClientException {
        DefaultMQProducer producer = new DefaultMQProducer(producerGroup);
        producer.setNamesrvAddr(nameServer);
        producer.setSendMsgTimeout(3000);
        producer.setRetryTimesWhenSendFailed(0);
        producer.start();
        return producer;
    }

    @Bean(destroyMethod = "shutdown")
    public DefaultMQPushConsumer refundMqConsumer(
            @Value("${flashledger.rocketmq.name-server}") String nameServer,
            @Value("${flashledger.rocketmq.refund-consumer-group}") String consumerGroup,
            @Value("${flashledger.rocketmq.refund-topic}") String topic,
            @Value("${flashledger.rocketmq.refund-tag}") String tag,
            @Value("${flashledger.rocketmq.refund-consumer-threads:20}") int consumerThreads,
            @Value("${flashledger.rocketmq.max-reconsume-times:5}") int maxReconsumeTimes,
            RefundConsumer listener) throws MQClientException {
        DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(consumerGroup);
        consumer.setNamesrvAddr(nameServer);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_LAST_OFFSET);
        consumer.setConsumeThreadMin(consumerThreads);
        consumer.setConsumeThreadMax(consumerThreads);
        consumer.setMaxReconsumeTimes(maxReconsumeTimes);
        consumer.subscribe(topic, tag);
        consumer.registerMessageListener(listener);
        consumer.start();
        log.info("退款 MQ 消费配置生效：group={} topic={} tag={} threads={} maxReconsumeTimes={}",
                consumerGroup, topic, tag, consumerThreads, maxReconsumeTimes);
        return consumer;
    }
}
