package com.flashledger.infra.mq;

/**
 * 结算事件生产者：按 shopId 顺序投递核销产生的 SETTLE 消息。
 */
public interface SettleProducer {

    /**
     * 发送一条 SETTLE 消息。
     *
     * @param shopId  商户 id，用于选择队列保证同商户有序
     * @param orderId 订单号，作为消息 key
     * @param payload 消息体 JSON
     * @return true 表示 Broker 确认接收
     */
    boolean send(Long shopId, Long orderId, String payload);
}
