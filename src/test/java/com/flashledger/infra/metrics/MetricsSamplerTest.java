package com.flashledger.infra.metrics;

import com.flashledger.reconcile.mapper.ReconcileSnapshotMapper;
import com.flashledger.refund.mapper.RefundOrderMapper;
import com.flashledger.voucher.mapper.SeckillVoucherMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 应用内指标采样单测：退款积压与采样成功率的写入。
 */
class MetricsSamplerTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final OrderMetrics metrics = new OrderMetrics(registry);

    @Test
    void sampleRecordsRefundPendingAndSuccess() {
        SeckillVoucherMapper seckill = mock(SeckillVoucherMapper.class);
        ReconcileSnapshotMapper snapshot = mock(ReconcileSnapshotMapper.class);
        RefundOrderMapper refund = mock(RefundOrderMapper.class);
        when(seckill.selectActiveVoucherIds(any(LocalDateTime.class))).thenReturn(List.of());
        when(refund.countPending()).thenReturn(7L);

        new MetricsSampler(seckill, snapshot, mock(StringRedisTemplate.class), metrics, refund).sample();

        assertEquals(7.0, registry.get("fl_refund_pending").gauge().value());
        assertEquals(1.0, registry.get("fl_metrics_sample_total")
                .tags("job", "app", "result", "success").counter().count());
    }

    @Test
    void sampleMarksFailedWhenVoucherQueryFails() {
        SeckillVoucherMapper seckill = mock(SeckillVoucherMapper.class);
        ReconcileSnapshotMapper snapshot = mock(ReconcileSnapshotMapper.class);
        RefundOrderMapper refund = mock(RefundOrderMapper.class);
        when(seckill.selectActiveVoucherIds(any(LocalDateTime.class)))
                .thenThrow(new IllegalStateException("db down"));
        when(refund.countPending()).thenReturn(7L);

        new MetricsSampler(seckill, snapshot, mock(StringRedisTemplate.class), metrics, refund).sample();

        assertEquals(7.0, registry.get("fl_refund_pending").gauge().value());
        assertEquals(1.0, registry.get("fl_metrics_sample_total")
                .tags("job", "app", "result", "failed").counter().count());
        assertEquals(0.0, registry.get("fl_metrics_sample_total")
                .tags("job", "app", "result", "success").counter().count());
    }
}
