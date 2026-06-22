package com.flashledger.infra.metrics;

import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 指标门面单测：标签、计数、计时器和 Gauge 的取值。
 */
class OrderMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final OrderMetrics metrics = new OrderMetrics(registry);

    @Test
    void orderResultAndLatencyAreRecorded() {
        metrics.orderResult("ok");

        assertEquals(1.0, registry.get("fl_order_requests_total")
                .tag("result", "ok").counter().count());

        Timer.Sample sample = metrics.startOrder();
        metrics.stopOrder(sample);

        assertEquals(1L, registry.get("fl_order_latency_seconds").timer().count());
    }

    @Test
    void gaugesExposeLatestSampledValues() {
        metrics.pendSize(1L, 3);
        metrics.stockDiff(1L, -2);

        assertEquals(3.0, registry.get("fl_pend_size")
                .tag("voucher", "1").gauge().value());
        assertEquals(-2.0, registry.get("fl_stock_diff")
                .tag("voucher", "1").gauge().value());
    }

    @Test
    void failureDuplicateAndScanCountersAreTagged() {
        metrics.consumeFailed("transient");
        metrics.duplicate(1L, 2);
        metrics.mqSendFailed("fl-order-topic");
        metrics.timeoutScan(true);

        assertEquals(1.0, registry.get("fl_consume_fail_total")
                .tag("reason", "transient").counter().count());
        assertEquals(2.0, registry.get("fl_consume_duplicate_total")
                .tag("voucher", "1").counter().count());
        assertEquals(1.0, registry.get("fl_mq_send_fail_total")
                .tag("topic", "fl-order-topic").counter().count());
        assertEquals(1.0, registry.get("fl_timeout_cancel_scan_total")
                .tag("hit", "true").counter().count());
    }
}