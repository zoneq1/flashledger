package com.flashledger.refund.service;

import com.flashledger.refund.dto.RefundMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 演示退款网关：恒成功，仅记录日志，后续替换为真实支付通道实现。
 */
@Component
public class MockRefundGateway implements RefundGateway {

    private static final Logger log = LoggerFactory.getLogger(MockRefundGateway.class);

    @Override
    public void refund(RefundMessage message) {
        log.info("模拟退款网关成功 refundId={} orderId={} amount={}",
                message.refundId(), message.orderId(), message.amount());
    }
}
