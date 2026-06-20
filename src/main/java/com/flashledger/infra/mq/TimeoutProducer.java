package com.flashledger.infra.mq;

/**
 * 超时取消消息发送端口，测试中用 mock 替代真实 RocketMQ。
 */
public interface TimeoutProducer {

    /**
     * 发送一条延时取消消息。
     *
     * @return true 表示 Broker 确认成功
     */
    boolean send(Long orderId);
}