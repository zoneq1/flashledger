package com.flashledger.infra.mq;

import com.flashledger.order.dto.OrderMessage;

/**
 * 下单消息发送端口，测试中用 mock 替代真实 RocketMQ。
 */
public interface OrderProducer {

    /**
     * 同步发送一条下单消息。
     *
     * @return true 表示 Broker 确认成功
     */
    boolean send(OrderMessage message);
}