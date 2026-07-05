package com.flashledger.infra.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 核心指标门面：集中定义指标名与标签，避免业务代码直接拼 Micrometer API。
 * <p>标签只使用结果、topic、voucherId 等低基数维度，禁止带订单号/用户号。</p>
 */
@Component
public class OrderMetrics {

    private final MeterRegistry registry;
    private final Timer orderLatency;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final Map<String, DistributionSummary> summaries = new ConcurrentHashMap<>();
    private final Map<Long, AtomicInteger> pendSizes = new ConcurrentHashMap<>();
    private final Map<Long, AtomicInteger> stockDiffs = new ConcurrentHashMap<>();

    public OrderMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.orderLatency = Timer.builder("fl_order_latency_seconds")
                .description("秒杀请求处理耗时")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry);
        // 预注册固定标签组合，保证应用启动后 /actuator/prometheus 就能看到指标名
        for (String result : List.of("ok", "duplicate", "sold_out", "error")) {
            counter("fl_order_requests_total", "result", result);
        }
        for (String reason : List.of("parse", "transient", "unknown", "stock")) {
            counter("fl_consume_fail_total", "reason", reason);
        }
        for (String result : List.of("success", "failed")) {
            counter("fl_reconcile_run_total", "result", result);
        }
        counter("fl_timeout_cancel_scan_total", "hit", "true");
        counter("fl_timeout_cancel_scan_total", "hit", "false");
        for (String dimension : List.of("user", "ip")) {
            counter("fl_ratelimit_rejected_total", "dimension", dimension);
        }
        for (String result : List.of("allowed", "rejected")) {
            counter("fl_ratelimit_requests_total", "result", result);
        }
    }

    /**
     * 限流拒绝次数：dimension=user/ip。
     */
    public void rateLimitRejected(String dimension) {
        counter("fl_ratelimit_rejected_total", "dimension", dimension).increment();
    }

    /**
     * 限流请求结果：allowed/rejected，用于算拒绝率。
     */
    public void rateLimitRequest(String result) {
        counter("fl_ratelimit_requests_total", "result", result).increment();
    }

    public Timer.Sample startOrder() {
        return Timer.start(registry);
    }

    public void stopOrder(Timer.Sample sample) {
        sample.stop(orderLatency);
    }

    /**
     * 秒杀结果：ok/duplicate/sold_out/error。
     */
    public void orderResult(String result) {
        counter("fl_order_requests_total", "result", result).increment();
    }

    /**
     * 下单消息发送失败；topic 区分订单/超时两类消息。
     */
    public void mqSendFailed(String topic) {
        counter("fl_mq_send_fail_total", "topic", topic).increment();
    }

    /**
     * 消费失败原因：parse/transient/unknown/stock。
     */
    public void consumeFailed(String reason) {
        counter("fl_consume_fail_total", "reason", reason).increment();
    }

    /**
     * 消费回调实际批大小。
     */
    public void consumeBatch(String topic, int size) {
        summaries.computeIfAbsent(topic, key -> DistributionSummary.builder("fl_consume_batch_size")
                        .description("消费回调实际批大小")
                        .tag("topic", key)
                        .register(registry))
                .record(size);
    }

    /**
     * 重复消息数：同一 orderId 已落库，被唯一键忽略。
     */
    public void duplicate(Long voucherId, int count) {
        counter("fl_consume_duplicate_total", "voucher", String.valueOf(voucherId))
                .increment(count);
    }

    /**
     * 在途台账条数，按活动券标签。
     */
    public void pendSize(Long voucherId, int size) {
        AtomicInteger value = pendSizes.computeIfAbsent(voucherId, id -> {
            AtomicInteger gaugeValue = new AtomicInteger();
            Gauge.builder("fl_pend_size", gaugeValue, v -> v.get())
                    .description("在途台账条数")
                    .tag("voucher", String.valueOf(id))
                    .register(registry);
            return gaugeValue;
        });
        value.set(size);
    }

    /**
     * 最近一次对账的库存差，按活动券标签。
     */
    public void stockDiff(Long voucherId, int diff) {
        AtomicInteger value = stockDiffs.computeIfAbsent(voucherId, id -> {
            AtomicInteger gaugeValue = new AtomicInteger();
            Gauge.builder("fl_stock_diff", gaugeValue, v -> v.get())
                    .description("最近一次对账库存差")
                    .tag("voucher", String.valueOf(id))
                    .register(registry);
            return gaugeValue;
        });
        value.set(diff);
    }

    /**
     * DB 库存不足或对账发现差异的次数。
     */
    public void stockDrift(Long voucherId) {
        counter("fl_stock_drift_total", "voucher", String.valueOf(voucherId)).increment();
    }

    /**
     * 对账轮次结果：success/failed。
     */
    public void reconcile(String result) {
        counter("fl_reconcile_run_total", "result", result).increment();
    }

    /**
     * 超时取消扫描：hit 表示本轮是否处理到订单。
     */
    public void timeoutScan(boolean hit) {
        counter("fl_timeout_cancel_scan_total", "hit", Boolean.toString(hit)).increment();
    }

    private Counter counter(String name, String tagKey, String tagValue) {
        String key = name + "|" + tagKey + "|" + tagValue;
        return counters.computeIfAbsent(key, ignored -> Counter.builder(name)
                .tag(tagKey, tagValue)
                .register(registry));
    }
}