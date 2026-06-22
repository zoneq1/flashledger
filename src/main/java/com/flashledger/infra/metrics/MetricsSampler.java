package com.flashledger.infra.metrics;

import com.flashledger.reconcile.domain.ReconcileSnapshot;
import com.flashledger.reconcile.mapper.ReconcileSnapshotMapper;
import com.flashledger.voucher.mapper.SeckillVoucherMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 按活动券周期性采样台账与库存差，避免每次抓取都查 Redis/DB。
 */
@Component
@Profile("!test")
public class MetricsSampler {

    private static final Logger log = LoggerFactory.getLogger(MetricsSampler.class);

    private final SeckillVoucherMapper seckillVoucherMapper;
    private final ReconcileSnapshotMapper snapshotMapper;
    private final StringRedisTemplate redis;
    private final OrderMetrics metrics;

    public MetricsSampler(SeckillVoucherMapper seckillVoucherMapper,
                          ReconcileSnapshotMapper snapshotMapper,
                          StringRedisTemplate redis,
                          OrderMetrics metrics) {
        this.seckillVoucherMapper = seckillVoucherMapper;
        this.snapshotMapper = snapshotMapper;
        this.redis = redis;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${flashledger.metrics.sample-interval-ms:15000}",
            initialDelayString = "${flashledger.metrics.sample-initial-delay-ms:15000}")
    public void sample() {
        List<Long> voucherIds;
        try {
            voucherIds = seckillVoucherMapper.selectActiveVoucherIds(LocalDateTime.now());
        } catch (Exception e) {
            log.warn("指标采样查询活动券失败", e);
            return;
        }
        for (Long voucherId : voucherIds) {
            sampleOne(voucherId);
        }
    }

    private void sampleOne(Long voucherId) {
        try {
            Long pend = redis.opsForZSet().zCard("seckill:pend:" + voucherId);
            metrics.pendSize(voucherId, pend == null ? 0 : pend.intValue());

            ReconcileSnapshot latest = snapshotMapper.selectLatest(voucherId);
            metrics.stockDiff(voucherId, latest == null || latest.getDiff() == null
                    ? 0 : latest.getDiff());
        } catch (Exception e) {
            log.warn("指标采样失败 voucherId={}", voucherId, e);
        }
    }
}