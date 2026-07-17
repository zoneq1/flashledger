package com.flashledger.infra.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * MQ 指标采样单测：用内存数据源验证堆积/重试/死信标签与采样成功率。
 */
class MqMetricsSamplerTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final OrderMetrics metrics = new OrderMetrics(registry);

    private MqMetricsSampler sampler(MqMetricsSource source) {
        return new MqMetricsSampler(source, metrics,
                "fl-order-topic", "fl-settle-topic", "fl-refund-topic",
                "fl-order-consumer", "fl-timeout-consumer",
                "fl-settle-consumer", "fl-refund-consumer");
    }

    @Test
    void sampleWritesLagRetryAndDlqGauges() {
        FakeSource source = new FakeSource();
        source.lag.put("fl-order-topic|fl-order-consumer", 5L);
        source.lag.put("fl-settle-topic|fl-settle-consumer", 2L);
        source.lag.put("fl-refund-topic|fl-refund-consumer", 1L);
        source.lag.put("%RETRY%fl-order-consumer|fl-order-consumer", 3L);
        source.sizes.put("%DLQ%fl-order-consumer", 1L);

        sampler(source).sample();

        assertEquals(5.0, registry.get("fl_mq_consume_lag")
                .tags("topic", "fl-order-topic", "group", "fl-order-consumer")
                .gauge().value());
        assertEquals(0.0, registry.get("fl_mq_consume_lag")
                .tags("topic", "fl-order-topic", "group", "fl-timeout-consumer")
                .gauge().value());
        assertEquals(2.0, registry.get("fl_mq_consume_lag")
                .tags("topic", "fl-settle-topic", "group", "fl-settle-consumer")
                .gauge().value());
        assertEquals(3.0, registry.get("fl_mq_retry_topic_size")
                .tag("group", "fl-order-consumer").gauge().value());
        assertEquals(1.0, registry.get("fl_dlq_size")
                .tag("topic", "%DLQ%fl-order-consumer").gauge().value());
        assertEquals(1.0, registry.get("fl_metrics_sample_total")
                .tags("job", "mq", "result", "success").counter().count());
    }

    @Test
    void sampleMarksFailedWhenMetricQueryThrows() {
        FakeSource source = new FakeSource();
        source.lag.put("fl-order-topic|fl-order-consumer", 5L);
        source.failures.add("lag:%RETRY%fl-order-consumer|fl-order-consumer");

        sampler(source).sample();

        assertEquals(5.0, registry.get("fl_mq_consume_lag")
                .tags("topic", "fl-order-topic", "group", "fl-order-consumer")
                .gauge().value());
        assertEquals(1.0, registry.get("fl_metrics_sample_total")
                .tags("job", "mq", "result", "failed").counter().count());
        assertEquals(0.0, registry.get("fl_metrics_sample_total")
                .tags("job", "mq", "result", "success").counter().count());
    }

    @Test
    void preRegisteredGaugesExistBeforeFirstSample() {
        sampler(new FakeSource());

        assertEquals(0.0, registry.get("fl_mq_consume_lag")
                .tags("topic", "fl-refund-topic", "group", "fl-refund-consumer")
                .gauge().value());
        assertEquals(0.0, registry.get("fl_dlq_size")
                .tag("topic", "%DLQ%fl-settle-consumer").gauge().value());
    }

    /**
     * 内存数据源：按 topic|group 返回堆积，按 topic 返回消息量，可注入失败。
     */
    private static class FakeSource implements MqMetricsSource {

        private final Map<String, Long> lag = new HashMap<>();
        private final Map<String, Long> sizes = new HashMap<>();
        private final Set<String> failures = new HashSet<>();

        @Override
        public long consumerLag(String topic, String group) {
            if (failures.contains("lag:" + topic + "|" + group)) {
                throw new IllegalStateException("模拟失败");
            }
            return lag.getOrDefault(topic + "|" + group, 0L);
        }

        @Override
        public long topicSize(String topic) {
            if (failures.contains("topic:" + topic)) {
                throw new IllegalStateException("模拟失败");
            }
            return sizes.getOrDefault(topic, 0L);
        }
    }
}
