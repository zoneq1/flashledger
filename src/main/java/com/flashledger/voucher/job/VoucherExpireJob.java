package com.flashledger.voucher.job;

import com.flashledger.voucher.service.VoucherExpireService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 秒杀券过期任务：定时把超过活动结束时间的上架秒杀券自动置为过期。
 */
@Component
public class VoucherExpireJob {

    private static final Logger log = LoggerFactory.getLogger(VoucherExpireJob.class);

    private final VoucherExpireService voucherExpireService;

    public VoucherExpireJob(VoucherExpireService voucherExpireService) {
        this.voucherExpireService = voucherExpireService;
    }

    @Scheduled(fixedDelayString = "${flashledger.voucher.expire.interval-ms:60000}",
            initialDelayString = "${flashledger.voucher.expire.initial-delay-ms:30000}")
    public void expire() {
        try {
            int count = voucherExpireService.expire();
            if (count > 0) {
                log.info("秒杀券过期下架完成 count={}", count);
            }
        } catch (Exception e) {
            log.error("秒杀券过期下架任务异常", e);
        }
    }
}
