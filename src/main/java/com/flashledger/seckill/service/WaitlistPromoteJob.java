package com.flashledger.seckill.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 候补递补定时兜底：事件触发失败或 Redis 释放缺口由该任务定期收敛。
 */
@Component
@Profile("!test")
public class WaitlistPromoteJob {

    private static final Logger log = LoggerFactory.getLogger(WaitlistPromoteJob.class);

    private final WaitlistService waitlistService;

    public WaitlistPromoteJob(WaitlistService waitlistService) {
        this.waitlistService = waitlistService;
    }

    @Scheduled(fixedDelayString = "${flashledger.waitlist.promote-interval-ms:5000}",
            initialDelayString = "${flashledger.waitlist.promote-initial-delay-ms:10000}")
    public void poll() {
        try {
            waitlistService.promoteAll();
        } catch (Exception e) {
            log.error("候补递补定时任务异常", e);
        }
    }
}
