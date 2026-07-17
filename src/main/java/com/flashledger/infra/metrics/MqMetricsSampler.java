package com.flashledger.infra.metrics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * MQ Admin 指标采样：按消费组采集堆积、重试主题与死信主题消息量，并记录采样成功率。
 * <p>topic / group 不存在时由数据源按 0 返回，不算失败。</p>
 */
@Component
@Profile("!test & !smoke")
public class MqMetricsSampler {

    private static final Logger log = LoggerFactory.getLogger(MqMetricsSampler.class);

    private final MqMetricsSource source;
    private final OrderMetrics metrics;
    private final List<Target> targets;

    public MqMetricsSampler(MqMetricsSource source,
                            OrderMetrics metrics,
                            @Value("${flashledger.rocketmq.order-topic}") String orderTopic,
                            @Value("${flashledger.rocketmq.settle-topic}") String settleTopic,
                            @Value("${flashledger.rocketmq.refund-topic}") String refundTopic,
                            @Value("${flashledger.rocketmq.consumer-group}") String orderGroup,
                            @Value("${flashledger.rocketmq.timeout-consumer-group}") String timeoutGroup,
                            @Value("${flashledger.rocketmq.settle-consumer-group}") String settleGroup,
                            @Value("${flashledger.rocketmq.refund-consumer-group}") String refundGroup) {
        this.source = source;
        this.metrics = metrics;
        this.targets = List.of(
                new Target(orderTopic, orderGroup),
                new Target(orderTopic, timeoutGroup),
                new Target(settleTopic, settleGroup),
                new Target(refundTopic, refundGroup));
        // 预注册指标与标签组合，保证消费组未上线时 /actuator/prometheus 也能看到指标名
        for (Target target : targets) {
            metrics.mqConsumeLag(target.topic(), target.group(), 0);
            metrics.mqRetryTopicSize(target.group(), 0);
            metrics.dlqSize(dlqTopic(target.group()), 0);
        }
    }

    @Scheduled(fixedDelayString = "${flashledger.metrics.sample-interval-ms:15000}",
            initialDelayString = "${flashledger.metrics.sample-initial-delay-ms:15000}")
    public void sample() {
        boolean ok = true;
        for (Target target : targets) {
            try {
                long lag = source.consumerLag(target.topic(), target.group());
                metrics.mqConsumeLag(target.topic(), target.group(), lag);
            } catch (Exception e) {
                ok = false;
                log.warn("MQ 消费堆积采样失败 topic={} group={} err={}",
                        target.topic(), target.group(), e.toString());
            }
            try {
                // 重试主题的堆积 = 该消费组在 %RETRY% 主题上的位点差；
                // 不能用 max-min，否则会把已重试成功但日志尚未过期的消息也算进来
                long retryLag = source.consumerLag(retryTopic(target.group()), target.group());
                metrics.mqRetryTopicSize(target.group(), retryLag);
            } catch (Exception e) {
                ok = false;
                log.warn("MQ 重试主题采样失败 group={} err={}", target.group(), e.toString());
            }
            try {
                long dlqSize = source.topicSize(dlqTopic(target.group()));
                metrics.dlqSize(dlqTopic(target.group()), dlqSize);
            } catch (Exception e) {
                ok = false;
                log.warn("MQ 死信主题采样失败 group={} err={}", target.group(), e.toString());
            }
        }
        metrics.sampleResult("mq", ok ? "success" : "failed");
    }

    private static String retryTopic(String group) {
        return "%RETRY%" + group;
    }

    private static String dlqTopic(String group) {
        return "%DLQ%" + group;
    }

    private record Target(String topic, String group) {
    }
}
