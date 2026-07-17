package com.flashledger.infra.metrics;

/**
 * MQ 指标数据源抽象：单元测试注入内存实现，生产实现调用 RocketMQ Admin API。
 */
public interface MqMetricsSource {

    /**
     * 消费组在指定 topic 上的堆积量（brokerOffset - consumerOffset，按队列求和）。
     * 不存在的 topic/group 由实现按 0 返回。
     */
    long consumerLag(String topic, String group);

    /**
     * topic 当前消息总量（各队列 maxOffset - minOffset 之和）。
     */
    long topicSize(String topic);
}
