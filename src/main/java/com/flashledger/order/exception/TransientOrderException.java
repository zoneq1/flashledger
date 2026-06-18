package com.flashledger.order.exception;

/**
 * 订单落库的瞬时故障：连接断、死锁、超时等。
 * <p>消费者捕获后返回 RECONSUME_LATER，由 Broker 退避重投；重投超限进入 DLQ。</p>
 */
public class TransientOrderException extends RuntimeException {

    public TransientOrderException(String message, Throwable cause) {
        super(message, cause);
    }
}