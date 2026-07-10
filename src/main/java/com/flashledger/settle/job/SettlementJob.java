package com.flashledger.settle.job;

import com.flashledger.settle.service.SettlementService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * 每日 00:30 全量重算前一日的商户日结草稿；测试 profile 下手动调用 Service。
 */
@Component
@Profile("!test")
public class SettlementJob {

    private static final Logger log = LoggerFactory.getLogger(SettlementJob.class);

    private final SettlementService settlementService;

    public SettlementJob(SettlementService settlementService) {
        this.settlementService = settlementService;
    }

    /**
     * 定时入口：重算昨日有核销或退款活动的商户；异常只记录，不中断调度。
     */
    @Scheduled(cron = "${flashledger.settle.daily-cron:0 30 0 * * ?}")
    public void rebuildYesterday() {
        LocalDate yesterday = LocalDate.now().minusDays(1);
        try {
            int shops = settlementService.rebuildAll(yesterday);
            log.info("日结单全量重算完成 statDate={} shops={}", yesterday, shops);
        } catch (RuntimeException e) {
            log.error("日结单全量重算失败 statDate={}", yesterday, e);
        }
    }
}
