package com.flashledger.reconcile.job;

import com.flashledger.reconcile.service.ReconcileService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 每 60s 对进行中的秒杀活动做一次对账；测试 profile 下手动调 Service。
 */
@Component
@Profile("!test")
public class ReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(ReconcileJob.class);

    private final ReconcileService reconcileService;

    public ReconcileJob(ReconcileService reconcileService) {
        this.reconcileService = reconcileService;
    }

    @Scheduled(fixedDelayString = "${flashledger.reconcile.interval-ms:60000}",
            initialDelayString = "${flashledger.reconcile.initial-delay-ms:30000}")
    public void run() {
        try {
            reconcileService.reconcileAll();
        } catch (RuntimeException e) {
            log.error("定时对账失败", e);
        }
    }
}