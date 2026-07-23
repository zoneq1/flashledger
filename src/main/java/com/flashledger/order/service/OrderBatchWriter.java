package com.flashledger.order.service;

import com.flashledger.infra.metrics.OrderMetrics;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.dto.OrderMessage;
import com.flashledger.order.exception.TransientOrderException;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.voucher.mapper.SeckillVoucherMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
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
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 下单消息同步批量落库：按 voucherId 分组，用实际插入行数扣减库存。
 * <p>瞬时故障抛 {@link TransientOrderException}，由消费者返回 Broker 重投；
 * DB 库存不足按 §6.2.2 补偿后返回成功，不重投。</p>
 */
@Component
public class OrderBatchWriter {

    private static final Logger log = LoggerFactory.getLogger(OrderBatchWriter.class);

    private final VoucherOrderMapper orderMapper;
    private final SeckillVoucherMapper seckillVoucherMapper;
    private final StringRedisTemplate redis;
    private final TransactionTemplate transactionTemplate;
    private final OrderMetrics metrics;

    public OrderBatchWriter(VoucherOrderMapper orderMapper,
                            SeckillVoucherMapper seckillVoucherMapper,
                            StringRedisTemplate redis,
                            PlatformTransactionManager transactionManager,
                            OrderMetrics metrics) {
        this.orderMapper = orderMapper;
        this.seckillVoucherMapper = seckillVoucherMapper;
        this.redis = redis;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.metrics = metrics;
    }

    /**
     * 同步落库一批消息；调用线程会等待事务结果。
     */
    public void writeBatch(List<OrderMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return;
        }
        Map<Long, List<OrderMessage>> byVoucher = messages.stream()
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

        try {
            Integer inserted = transactionTemplate.execute(status -> {
                List<VoucherOrder> orders = rows.stream().map(this::toEntity).toList();
                int n = orderMapper.insertIgnoreBatch(orders);
                if (n > 0) {
                    int updated = seckillVoucherMapper.decreaseStock(voucherId, n);
                    if (updated == 0) {
                        throw new StockExhaustedException(voucherId, n);
                    }
                }
                return n;
            });
            int insertedCount = inserted == null ? 0 : inserted;
            int duplicates = rows.size() - insertedCount;
            if (duplicates > 0) {
                metrics.duplicate(voucherId, duplicates);
                handleBuyerDuplicates(voucherId, rows);
            }
            clearPending(voucherId, rows);
            log.info("批量落库完成，voucherId={}，本批={}，实际插入={}",
                    voucherId, rows.size(), insertedCount);
        } catch (StockExhaustedException e) {
            // DB 库存不足是业务失败，重投不会成功；补偿 Redis 后 ACK
            metrics.stockDrift(voucherId);
            metrics.consumeFailed("stock");
            compensateStockExhausted(voucherId, rows);
            log.error("数据库库存不足，已补偿 Redis，voucherId={}，本批={}", voucherId, rows.size(), e);
        } catch (DataAccessException e) {
            throw new TransientOrderException(
                    "订单落库瞬时失败，voucherId=" + voucherId + "，本批=" + rows.size(), e);
        } catch (RuntimeException e) {
            throw new TransientOrderException(
                    "订单落库未归类异常，voucherId=" + voucherId + "，本批=" + rows.size(), e);
        }
    }

    private VoucherOrder toEntity(OrderMessage message) {
        VoucherOrder order = new VoucherOrder();
        order.setId(message.orderId());
        order.setUserId(message.userId());
        order.setVoucherId(message.voucherId());
        order.setBuyerKey(message.userId() + ":" + message.voucherId());
        order.setAmount(message.amount());
        order.setStatus(1);
        order.setCreateTime(LocalDateTime.ofInstant(
                Instant.ofEpochMilli(message.createTime()), ZoneId.systemDefault()));
        return order;
    }

    /**
     * 插入被忽略的行可能是同一消息重投（原订单已在库），也可能是 Redis 占位丢失后
     * 同一用户的新预扣被 buyer_key 唯一索引挡住。后者要回补 Redis 并指回历史原单。
     */
    private void handleBuyerDuplicates(Long voucherId, List<OrderMessage> rows) {
        List<Long> orderIds = rows.stream().map(OrderMessage::orderId).toList();
        Set<Long> existingIds = orderMapper.selectBatchIds(orderIds).stream()
                .map(VoucherOrder::getId)
                .collect(Collectors.toSet());
        for (OrderMessage message : rows) {
            if (existingIds.contains(message.orderId())) {
                continue;
            }
            VoucherOrder original = orderMapper.selectByBuyerKey(
                    message.userId() + ":" + message.voucherId());
            if (original != null && !original.getId().equals(message.orderId())) {
                compensateBuyerDuplicate(voucherId, message, original.getId());
            }
        }
    }

    /**
     * 买家永久限购命中：退还本次 Redis 预扣、删除新单快照，并把占位指回原单号。
     */
    private void compensateBuyerDuplicate(Long voucherId, OrderMessage message, Long originalOrderId) {
        String stockKey = "seckill:stock:" + voucherId;
        String pendingKey = "seckill:pend:" + voucherId;
        String orderKey = "seckill:order:" + voucherId;
        String retryKey = "seckill:retry:" + voucherId;
        String userId = String.valueOf(message.userId());
        String newOrderId = String.valueOf(message.orderId());
        try {
            if (Boolean.TRUE.equals(redis.hasKey(stockKey))) {
                redis.opsForValue().increment(stockKey);
            }
            redis.opsForZSet().remove(pendingKey, message.userId() + ":" + message.orderId());
            Object current = redis.opsForHash().get(orderKey, userId);
            if (current == null || newOrderId.equals(current)) {
                redis.opsForHash().put(orderKey, userId, String.valueOf(originalOrderId));
            }
            redis.opsForHash().delete(retryKey, newOrderId);
            redis.delete("seckill:order:meta:" + message.orderId());
        } catch (Exception e) {
            log.error("永久限购兜底补偿 Redis 失败，voucherId={}，orderId={}，原单={}",
                    voucherId, message.orderId(), originalOrderId, e);
        }
        log.warn("买家已有同券订单，取消本次预扣并指向原单 voucherId={} newOrderId={} originalOrderId={}",
                voucherId, message.orderId(), originalOrderId);
    }

    /**
     * 提交成功后清理在途台账；唯一索引命中（重复消息）也视为成功。
     */
    private void clearPending(Long voucherId, List<OrderMessage> rows) {
        String key = "seckill:pend:" + voucherId;
        for (OrderMessage message : rows) {
            try {
                redis.opsForZSet().remove(key, message.userId() + ":" + message.orderId());
            } catch (Exception e) {
                // 台账清理失败不回滚已提交订单；残留条目由后续对账处理
                log.warn("清理在途台账失败 orderId={}", message.orderId(), e);
            }
        }
    }

    /**
     * §6.2.2：DB 库存不足时退还 Redis 预扣、清台账、清参与者与重试记录。
     */
    private void compensateStockExhausted(Long voucherId, List<OrderMessage> rows) {
        // 事务已回滚：已在库的是重复消息，不应退还库存；不在库的才是本次预扣失败的新单
        List<Long> orderIds = rows.stream().map(OrderMessage::orderId).toList();
        Set<Long> existing = orderMapper.selectBatchIds(orderIds).stream()
                .map(VoucherOrder::getId)
                .collect(Collectors.toSet());
        for (OrderMessage message : rows) {
            if (existing.contains(message.orderId())) {
                clearPending(voucherId, List.of(message));
                continue;
            }
            VoucherOrder original = orderMapper.selectByBuyerKey(
                    message.userId() + ":" + message.voucherId());
            if (original != null && !original.getId().equals(message.orderId())) {
                compensateBuyerDuplicate(voucherId, message, original.getId());
            } else {
                compensateOne(voucherId, message);
            }
        }
    }

    private void compensateOne(Long voucherId, OrderMessage message) {
        String stockKey = "seckill:stock:" + voucherId;
        String pendingKey = "seckill:pend:" + voucherId;
        String orderKey = "seckill:order:" + voucherId;
        String retryKey = "seckill:retry:" + voucherId;
        try {
            if (Boolean.TRUE.equals(redis.hasKey(stockKey))) {
                redis.opsForValue().increment(stockKey);
            }
            redis.opsForZSet().remove(pendingKey, message.userId() + ":" + message.orderId());
            Object current = redis.opsForHash().get(orderKey, String.valueOf(message.userId()));
            if (String.valueOf(message.orderId()).equals(current)) {
                redis.opsForHash().delete(orderKey, String.valueOf(message.userId()));
            }
            redis.opsForHash().delete(retryKey, String.valueOf(message.orderId()));
            redis.delete("seckill:order:meta:" + message.orderId());
        } catch (Exception e) {
            log.error("补偿 Redis 失败，voucherId={}，orderId={}",
                    voucherId, message.orderId(), e);
        }
    }

    /**
     * 事务内用于识别 DB 库存不足，触发回滚。
     */
    private static final class StockExhaustedException extends RuntimeException {

        private StockExhaustedException(Long voucherId, int n) {
            super("数据库库存不足，voucherId=" + voucherId + "，需要扣减=" + n);
        }
    }
}