package com.flashledger.refund.job;

import com.flashledger.refund.service.RefundExpireService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 过期券自动退款扫描任务：定时扫描已支付未核销且券已过期的订单。
 */
@Component
@Profile("!test")
public class RefundExpireScanJob {

    private static final Logger log = LoggerFactory.getLogger(RefundExpireScanJob.class);

    private final RefundExpireService refundExpireService;

    public RefundExpireScanJob(RefundExpireService refundExpireService) {
        this.refundExpireService = refundExpireService;
    }

    @Scheduled(fixedDelayString = "${flashledger.refund.expire-scan.interval-ms:60000}",
            initialDelayString = "${flashledger.refund.expire-scan.initial-delay-ms:30000}")
    public void scan() {
        try {
            int count = refundExpireService.expireRefund();
            if (count > 0) {
                log.info("过期券自动退款扫描完成 count={}", count);
            }
        } catch (Exception e) {
            log.error("过期券自动退款扫描任务异常", e);
        }
    }
}
