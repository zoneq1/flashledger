package com.flashledger.order.service;

import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.voucher.mapper.SeckillVoucherMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.stream.Collectors;

/**
 * 下单消息批量落库：队列缓冲 + 定时 flush，按实际插入行数扣减库存。
 */
@Component
public class OrderBatchWriter {

    private static final Logger log = LoggerFactory.getLogger(OrderBatchWriter.class);

    private final VoucherOrderMapper orderMapper;
    private final SeckillVoucherMapper seckillVoucherMapper;
    private final StringRedisTemplate redis;
    private final TransactionTemplate transactionTemplate;
    private final BlockingQueue<OrderMessage> queue;
    private final int maxRows;

    public OrderBatchWriter(VoucherOrderMapper orderMapper,
                            SeckillVoucherMapper seckillVoucherMapper,
                            StringRedisTemplate redis,
                            PlatformTransactionManager transactionManager,
                            @Value("${flashledger.seckill.batch.queue-capacity:4096}") int queueCapacity,
                            @Value("${flashledger.seckill.batch.max-rows:200}") int maxRows) {
        this.orderMapper = orderMapper;
        this.seckillVoucherMapper = seckillVoucherMapper;
        this.redis = redis;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.queue = new ArrayBlockingQueue<>(queueCapacity);
        this.maxRows = maxRows;
    }

    /**
     * 消费线程入队；队列满时阻塞，形成背压。
     */
    public void submit(OrderMessage message) throws InterruptedException {
        queue.put(message);
    }

    @Scheduled(fixedDelayString = "${flashledger.seckill.batch.flush-interval-ms:20}")
    public void flush() {
        List<OrderMessage> batch = new ArrayList<>(maxRows);
        queue.drainTo(batch, maxRows);
        if (batch.isEmpty()) {
            return;
        }

        Map<Long, List<OrderMessage>> byVoucher = batch.stream()
                .collect(Collectors.groupingBy(
                        OrderMessage::voucherId,
                        LinkedHashMap::new,
                        Collectors.toList()));
        byVoucher.forEach(this::writeGroup);
    }

    private void writeGroup(Long voucherId, List<OrderMessage> messages) {
        Map<Long, OrderMessage> unique = new LinkedHashMap<>();
        for (OrderMessage message : messages) {
            unique.putIfAbsent(message.orderId(), message);
        }
        List<OrderMessage> rows = new ArrayList<>(unique.values());
        int[] insertedRows = {0};

        try {
            transactionTemplate.executeWithoutResult(status -> {
                List<VoucherOrder> orders = rows.stream().map(this::toEntity).toList();
                int inserted = orderMapper.insertIgnoreBatch(orders);
                insertedRows[0] = inserted;
                if (inserted > 0) {
                    int updated = seckillVoucherMapper.decreaseStock(voucherId, inserted);
                    if (updated == 0) {
                        // 库存不足时回滚本批；台账保留，交给 W2-C 对账补偿
                        throw new IllegalStateException("数据库库存不足，voucherId=" + voucherId);
                    }
                }
            });
            clearPending(voucherId, rows);
            log.info("批量落库完成，voucherId={}，本批={}，实际插入={}",
                    voucherId, rows.size(), insertedRows[0]);
        } catch (Exception e) {
            // 不 ACK 失败之外的补偿：消息已 ACK，台账留在 Redis，W2-C 补发/对账处理
            log.error("批量落库失败，voucherId={} size={}", voucherId, rows.size(), e);
        }
    }

    private VoucherOrder toEntity(OrderMessage message) {
        VoucherOrder order = new VoucherOrder();
        order.setId(message.orderId());
        order.setUserId(message.userId());
        order.setVoucherId(message.voucherId());
        order.setAmount(message.amount());
        order.setStatus(1);
        order.setCreateTime(LocalDateTime.ofInstant(
                Instant.ofEpochMilli(message.createTime()), ZoneId.systemDefault()));
        return order;
    }

    private void clearPending(Long voucherId, List<OrderMessage> rows) {
        String key = "seckill:pend:" + voucherId;
        for (OrderMessage message : rows) {
            try {
                redis.opsForZSet().remove(key, message.userId() + ":" + message.orderId());
            } catch (Exception e) {
                log.warn("清理在途台账失败 orderId={}", message.orderId(), e);
            }
        }
    }
}