package com.flashledger.infra.config;

import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * 结算事件 MQ 配置：只创建生产者，消费者随 W4-C 日结一起接入。
 */
@Configuration
@Profile("!test & !smoke")
public class MqSettleConfig {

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
}
