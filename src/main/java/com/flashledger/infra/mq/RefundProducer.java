package com.flashledger.infra.mq;

/**
 * 退款事件发送接口，便于测试替换；消息 key 为退款单号。
 */
public interface RefundProducer {

    /**
     * 发送 REFUND 消息，返回 Broker 是否确认。
     */
    boolean send(Long refundId, String payload);
}
