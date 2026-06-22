package com.flashledger.order.job;

import com.flashledger.infra.metrics.OrderMetrics;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.order.service.TimeoutService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 超时取消扫描兜底：处理延时消息丢失或延迟过久的未支付订单。
 */
@Component
public class TimeoutScanJob {

    private static final Logger log = LoggerFactory.getLogger(TimeoutScanJob.class);

    private final VoucherOrderMapper orderMapper;
    private final TimeoutService timeoutService;
    private final long beforeMinutes;
    private final int limit;
    private final OrderMetrics metrics;

    public TimeoutScanJob(VoucherOrderMapper orderMapper,
                          TimeoutService timeoutService,
                          @Value("${flashledger.timeout.scan-before-minutes:35}") long beforeMinutes,
                          @Value("${flashledger.timeout.scan-limit:500}") int limit,
                          OrderMetrics metrics) {
        this.orderMapper = orderMapper;
        this.timeoutService = timeoutService;
        this.beforeMinutes = beforeMinutes;
        this.limit = limit;
        this.metrics = metrics;
    }

    /**
     * 扫描并取消超过时限的未支付订单，返回本轮处理条数。
     */
    @Scheduled(fixedDelayString = "${flashledger.timeout.scan-interval-ms:300000}",
            initialDelayString = "${flashledger.timeout.scan-initial-delay-ms:60000}")
    public int scan() {
        LocalDateTime before = LocalDateTime.now().minusMinutes(beforeMinutes);
        List<Long> orderIds = orderMapper.selectTimeoutIds(before, limit);
        int processed = 0;
        for (Long orderId : orderIds) {
            try {
                timeoutService.cancel(orderId);
                processed++;
            } catch (Exception e) {
                log.error("扫描取消订单失败 orderId={}", orderId, e);
            }
        }
        if (!orderIds.isEmpty()) {
            log.info("超时扫描完成 before={} candidates={} processed={}",
                    before, orderIds.size(), processed);
        }
        metrics.timeoutScan(processed > 0);
        return processed;
    }
}