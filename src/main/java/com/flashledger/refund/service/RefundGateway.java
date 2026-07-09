package com.flashledger.refund.service;

import com.flashledger.refund.dto.RefundMessage;

/**
 * 退款网关接口：以 refundId 为幂等键，执行失败时抛异常交由 MQ 重投。
 */
public interface RefundGateway {

    /**
     * 发起退款，成功返回；失败抛出异常。
     */
    void refund(RefundMessage message);
}
