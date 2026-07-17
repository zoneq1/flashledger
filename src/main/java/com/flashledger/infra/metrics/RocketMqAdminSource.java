package com.flashledger.infra.metrics;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.apache.rocketmq.client.exception.MQBrokerException;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.remoting.exception.RemotingException;
import org.apache.rocketmq.remoting.protocol.ResponseCode;
import org.apache.rocketmq.remoting.protocol.admin.ConsumeStats;
import org.apache.rocketmq.remoting.protocol.admin.OffsetWrapper;
import org.apache.rocketmq.remoting.protocol.admin.TopicOffset;
import org.apache.rocketmq.remoting.protocol.admin.TopicStatsTable;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 生产用 MQ 指标数据源：通过 RocketMQ Admin API 查询消费堆积与 topic 消息量。
 * <p>不存在的 topic / 消费组按 0 处理，避免未启动的消费链路触发采样失败。</p>
 */
@Component
@Profile("!test & !smoke")
public class RocketMqAdminSource implements MqMetricsSource {

    private static final Logger log = LoggerFactory.getLogger(RocketMqAdminSource.class);

    private final DefaultMQAdminExt admin;

    public RocketMqAdminSource(@Value("${flashledger.rocketmq.name-server}") String nameServer,
                               @Value("${flashledger.metrics.mq-admin-group:fl-metrics-admin}") String adminGroup) {
        this.admin = new DefaultMQAdminExt(adminGroup);
        this.admin.setNamesrvAddr(nameServer);
    }

    @PostConstruct
    public void start() throws MQClientException {
        admin.start();
        log.info("MQ Admin 指标数据源已启动");
    }

    @PreDestroy
    public void shutdown() {
        admin.shutdown();
    }

    @Override
    public long consumerLag(String topic, String group) {
        try {
            ConsumeStats stats = admin.examineConsumeStats(group, topic);
            if (stats == null || stats.getOffsetTable() == null) {
                return 0;
            }
            long lag = 0;
            for (OffsetWrapper wrapper : stats.getOffsetTable().values()) {
                lag += Math.max(0, wrapper.getBrokerOffset() - wrapper.getConsumerOffset());
            }
            return lag;
        } catch (MQBrokerException e) {
            if (notExist(e.getResponseCode(), topic, group)) {
                return 0;
            }
            throw new IllegalStateException("查询消费堆积失败 topic=" + topic + " group=" + group, e);
        } catch (MQClientException e) {
            if (notExist(e.getResponseCode(), topic, group)) {
                return 0;
            }
            throw new IllegalStateException("查询消费堆积失败 topic=" + topic + " group=" + group, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("查询消费堆积被中断 topic=" + topic + " group=" + group, e);
        } catch (RemotingException e) {
            throw new IllegalStateException("查询消费堆积失败 topic=" + topic + " group=" + group, e);
        }
    }

    @Override
    public long topicSize(String topic) {
        try {
            TopicStatsTable table = admin.examineTopicStats(topic);
            if (table == null || table.getOffsetTable() == null) {
                return 0;
            }
            long total = 0;
            for (TopicOffset offset : table.getOffsetTable().values()) {
                total += Math.max(0, offset.getMaxOffset() - offset.getMinOffset());
            }
            return total;
        } catch (MQBrokerException e) {
            if (notExist(e.getResponseCode(), topic, null)) {
                return 0;
            }
            throw new IllegalStateException("查询 topic 消息量失败 topic=" + topic, e);
        } catch (MQClientException e) {
            if (notExist(e.getResponseCode(), topic, null)) {
                return 0;
            }
            throw new IllegalStateException("查询 topic 消息量失败 topic=" + topic, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("查询 topic 消息量被中断 topic=" + topic, e);
        } catch (RemotingException e) {
            throw new IllegalStateException("查询 topic 消息量失败 topic=" + topic, e);
        }
    }

    private boolean notExist(int code, String topic, String group) {
        boolean known = code == ResponseCode.TOPIC_NOT_EXIST
                || code == ResponseCode.SUBSCRIPTION_GROUP_NOT_EXIST
                || code == ResponseCode.CONSUMER_NOT_ONLINE;
        if (known) {
            log.debug("MQ 统计对象不存在，按 0 处理 topic={} group={} code={}", topic, group, code);
        }
        return known;
    }
}
