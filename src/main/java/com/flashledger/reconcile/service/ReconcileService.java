package com.flashledger.reconcile.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.metrics.OrderMetrics;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.reconcile.domain.DiffItem;
import com.flashledger.reconcile.domain.DiffType;
import com.flashledger.reconcile.domain.ReconcileSnapshot;
import com.flashledger.reconcile.domain.ReconcileSummary;
import com.flashledger.reconcile.dto.ReconcileDiffVO;
import com.flashledger.reconcile.mapper.ReconcileSnapshotMapper;
import com.flashledger.voucher.domain.SeckillVoucher;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.mapper.SeckillVoucherMapper;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 对账服务：按 §6.5 口径计算差异，并执行补单、库存回写、冻结和台账清理。
 */
@Service
public class ReconcileService {

    private static final Logger log = LoggerFactory.getLogger(ReconcileService.class);

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    private final SeckillVoucherMapper seckillVoucherMapper;
    private final VoucherMapper voucherMapper;
    private final VoucherOrderMapper orderMapper;
    private final ReconcileSnapshotMapper snapshotMapper;
    private final StringRedisTemplate redis;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final DiffClassifier diffClassifier;
    private final OrderMetrics metrics;

    @Value("${flashledger.reconcile.stale-ms:60000}")
    private long staleMs;

    @Value("${flashledger.reconcile.lock-ttl-seconds:120}")
    private long lockTtlSeconds;

    @Value("${flashledger.reconcile.detail-limit:100}")
    private int detailLimit;

    public ReconcileService(SeckillVoucherMapper seckillVoucherMapper,
                            VoucherMapper voucherMapper,
                            VoucherOrderMapper orderMapper,
                            ReconcileSnapshotMapper snapshotMapper,
                            StringRedisTemplate redis,
                            TransactionTemplate transactionTemplate,
                            ObjectMapper objectMapper,
                            DiffClassifier diffClassifier,
                            OrderMetrics metrics) {
        this.seckillVoucherMapper = seckillVoucherMapper;
        this.voucherMapper = voucherMapper;
        this.orderMapper = orderMapper;
        this.snapshotMapper = snapshotMapper;
        this.redis = redis;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.diffClassifier = diffClassifier;
        this.metrics = metrics;
    }

    /**
     * 定时任务入口：扫描所有进行中的秒杀活动。
     */
    public ReconcileSummary reconcileAll() {
        return reconcile(null);
    }

    /**
     * 查询单券最近一次对账快照及差异明细；无快照返回 404。
     */
    public ReconcileDiffVO diff(Long voucherId) {
        if (voucherId == null) {
            throw new BizException(ResultCode.PARAM_INVALID, "缺少 voucherId");
        }
        ReconcileSnapshot snapshot = snapshotMapper.selectLatest(voucherId);
        if (snapshot == null) {
            throw new BizException(ResultCode.NOT_FOUND, "暂无对账快照");
        }
        List<DiffItem> details = new ArrayList<>();
        String detailJson = snapshot.getDetail();
        if (detailJson != null && !detailJson.isBlank()) {
            try {
                details = objectMapper.readValue(detailJson, new TypeReference<List<DiffItem>>() {
                });
            } catch (JsonProcessingException e) {
                log.warn("对账 detail 解析失败，voucherId={}，snapshotId={}",
                        voucherId, snapshot.getId(), e);
            }
        }
        return new ReconcileDiffVO(
                snapshot.getVoucherId(),
                snapshot.getStatTime(),
                snapshot.getInitStock(),
                snapshot.getDbSold(),
                snapshot.getRedisStock(),
                snapshot.getInFlight(),
                snapshot.getDiff(),
                snapshot.getDiffType(),
                details);
    }

    /**
     * 商户查询对账差异：校验券存在且属于当前商户绑定店铺，再返回最新快照。
     */
    public ReconcileDiffVO diffForShop(Long voucherId, Long shopId) {
        if (voucherId == null) {
            throw new BizException(ResultCode.PARAM_INVALID, "缺少 voucherId");
        }
        Voucher voucher = voucherMapper.selectById(voucherId);
        if (voucher == null) {
            throw new BizException(ResultCode.NOT_FOUND, "券不存在");
        }
        if (!shopId.equals(voucher.getShopId())) {
            throw new BizException(ResultCode.FORBIDDEN, "只能查看本店铺券的对账差异");
        }
        return diff(voucherId);
    }

    /**
     * @param voucherId 指定券时只对一张券执行，供管理端手动触发/测试
     */
    public ReconcileSummary reconcile(Long voucherId) {
        List<Long> voucherIds = voucherId == null
                ? seckillVoucherMapper.selectActiveVoucherIds(LocalDateTime.now())
                : List.of(voucherId);

        int scanned = 0;
        int consistent = 0;
        int repaired = 0;
        int drifted = 0;
        int frozen = 0;
        int lingering = 0;
        int inFlight = 0;
        int skipped = 0;
        int failed = 0;

        for (Long id : voucherIds) {
            String token = UUID.randomUUID().toString();
            if (!tryLock(id, token)) {
                skipped++;
                continue;
            }
            scanned++;
            try {
                Outcome outcome = reconcileOne(id);
                switch (outcome) {
                    case CONSISTENT -> consistent++;
                    case REPAIRED -> repaired++;
                    case DRIFTED -> drifted++;
                    case FROZEN -> frozen++;
                    case LINGERING -> lingering++;
                    case IN_FLIGHT -> inFlight++;
                    case FAILED -> failed++;
                }
            } catch (RuntimeException e) {
                failed++;
                log.error("对账执行失败，voucherId={}", id, e);
            } finally {
                unlock(id, token);
            }
        }

        ReconcileSummary summary = new ReconcileSummary(
                scanned, consistent, repaired, drifted, frozen, lingering, inFlight, skipped, failed);
        log.info("对账完成：{}", summary);
        metrics.reconcile(failed > 0 ? "failed" : "success");
        return summary;
    }

    private Outcome reconcileOne(Long voucherId) {
        SeckillVoucher seckillVoucher = seckillVoucherMapper.selectById(voucherId);
        Voucher voucher = voucherMapper.selectById(voucherId);
        if (seckillVoucher == null || voucher == null) {
            return Outcome.FAILED;
        }

        int initStock = value(seckillVoucher.getInitStock());
        int dbSold = value(seckillVoucher.getSold());
        String stockKey = "seckill:stock:" + voucherId;
        String pendKey = "seckill:pend:" + voucherId;

        int redisStock = parseInt(redis.opsForValue().get(stockKey));
        int lingeringCount = cleanupLingering(voucherId, pendKey);
        int inFlight = (int) zCard(pendKey);

        List<Pending> staleMissing = findStaleMissing(pendKey);
        int validInFlight = Math.max(0, inFlight - staleMissing.size());
        int diff = initStock - (dbSold + redisStock + validInFlight);

        DiffType type = diffClassifier.classify(diff, !staleMissing.isEmpty(), inFlight > 0);
        if (diff == 0 && lingeringCount > 0) {
            type = DiffType.LINGERING;
        }

        List<DiffItem> details = new ArrayList<>();
        for (Pending pending : staleMissing) {
            details.add(new DiffItem("STALE_PENDING", pending.orderId(), pending.userId()));
        }
        if (lingeringCount > 0) {
            details.add(new DiffItem("DB_ORDER_EXISTS", null, null));
        }

        saveSnapshot(voucherId, initStock, dbSold, redisStock, inFlight, diff, type, details);
        metrics.stockDiff(voucherId, diff);
        if (diff != 0) {
            metrics.stockDrift(voucherId);
        }

        if (diff == 0) {
            clearFailure(voucherId);
            return lingeringCount > 0 ? Outcome.LINGERING : Outcome.CONSISTENT;
        }
        if (type == null) {
            clearFailure(voucherId);
            return Outcome.IN_FLIGHT;
        }
        if (isExhausted(voucherId)) {
            log.error("[P1] 对账连续 3 轮未收敛，停止自动补偿，voucherId={}，diff={}", voucherId, diff);
            return Outcome.FAILED;
        }

        switch (type) {
            case MISSING_ORDER -> {
                int repaired = repairMissing(voucherId, voucher, staleMissing);
                if (repaired == 0) {
                    markFailure(voucherId);
                    return Outcome.FAILED;
                }
                markFailureIfNotConverged(voucherId, initStock, stockKey, pendKey);
                return Outcome.REPAIRED;
            }
            case STOCK_DRIFT -> {
                boolean rebuilt = rebuildStock(voucherId, stockKey, initStock - dbSold);
                if (!rebuilt) {
                    freeze(voucherId);
                    markFailure(voucherId);
                    return Outcome.FROZEN;
                }
                clearFailure(voucherId);
                return Outcome.DRIFTED;
            }
            case EXTRA_ORDER -> {
                freeze(voucherId);
                markFailure(voucherId);
                return Outcome.FROZEN;
            }
            case LINGERING -> {
                clearFailure(voucherId);
                return Outcome.LINGERING;
            }
            default -> {
                return Outcome.FAILED;
            }
        }
    }

    /**
     * 清理“台账有、DB 也有”的残留；返回清理条数。
     */
    private int cleanupLingering(Long voucherId, String pendKey) {
        Set<String> members = redis.opsForZSet().range(pendKey, 0, detailLimit - 1L);
        if (members == null || members.isEmpty()) {
            return 0;
        }
        int cleaned = 0;
        for (String member : members) {
            Pending pending = parse(member);
            if (pending == null) {
                continue;
            }
            if (orderMapper.selectById(pending.orderId()) != null) {
                cleanupLedger(voucherId, pending);
                cleaned++;
            }
        }
        return cleaned;
    }

    /**
     * 找出台账中预扣超过 60s、DB 仍无单的条目。
     */
    private List<Pending> findStaleMissing(String pendKey) {
        long cutoff = System.currentTimeMillis() - staleMs;
        Set<String> members = redis.opsForZSet().rangeByScore(pendKey, 0, cutoff, 0, detailLimit);
        List<Pending> result = new ArrayList<>();
        if (members == null) {
            return result;
        }
        for (String member : members) {
            Pending pending = parse(member);
            if (pending != null && orderMapper.selectById(pending.orderId()) == null) {
                result.add(pending);
            }
        }
        return result;
    }

    /**
     * 补单：INSERT IGNORE 成功才同步 sold，随后清台账。
     */
    private int repairMissing(Long voucherId, Voucher voucher, List<Pending> staleMissing) {
        int repaired = 0;
        BigDecimal amount = voucher.getPayValue() == null ? BigDecimal.ZERO : voucher.getPayValue();
        for (Pending pending : staleMissing) {
            VoucherOrder order = new VoucherOrder();
            order.setId(pending.orderId());
            order.setUserId(pending.userId());
            order.setVoucherId(voucherId);
            order.setAmount(amount);
            order.setStatus(1);
            order.setCreateTime(LocalDateTime.now());

            Integer inserted = transactionTemplate.execute(status -> {
                int n = orderMapper.insertIgnoreBatch(List.of(order));
                if (n > 0) {
                    seckillVoucherMapper.incrementSold(voucherId);
                }
                return n;
            });
            cleanupLedger(voucherId, pending);
            if (inserted != null && inserted > 0) {
                repaired++;
            }
        }
        return repaired;
    }

    private void cleanupLedger(Long voucherId, Pending pending) {
        redis.opsForZSet().remove("seckill:pend:" + voucherId, pending.member());
        redis.opsForHash().delete("seckill:order:" + voucherId, String.valueOf(pending.userId()));
        redis.opsForHash().delete("seckill:retry:" + voucherId, String.valueOf(pending.orderId()));
    }

    private boolean rebuildStock(Long voucherId, String stockKey, int target) {
        if (target < 0) {
            return false;
        }
        seckillVoucherMapper.updateStock(voucherId, target);
        Long ttl = redis.getExpire(stockKey, TimeUnit.SECONDS);
        if (ttl != null && ttl > 0) {
            redis.opsForValue().set(stockKey, String.valueOf(target), Duration.ofSeconds(ttl));
        } else {
            redis.opsForValue().set(stockKey, String.valueOf(target));
        }
        log.warn("库存漂移，已按 DB 口径回写：voucherId={}，stock={}", voucherId, target);
        return true;
    }

    private void freeze(Long voucherId) {
        voucherMapper.updateStatus(voucherId, 0);
        log.error("[P1] 对账发现多单，已冻结活动，voucherId={}", voucherId);
    }

    private void markFailureIfNotConverged(Long voucherId, int initStock,
                                           String stockKey, String pendKey) {
        SeckillVoucher current = seckillVoucherMapper.selectById(voucherId);
        if (current == null) {
            return;
        }
        int redisStock = parseInt(redis.opsForValue().get(stockKey));
        int inFlight = (int) zCard(pendKey);
        int diff = initStock - (value(current.getSold()) + redisStock + inFlight);
        if (diff == 0) {
            clearFailure(voucherId);
        } else {
            markFailure(voucherId);
        }
    }

    private void markFailure(Long voucherId) {
        String key = "reconcile:fail:" + voucherId;
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1) {
            redis.expire(key, Duration.ofMinutes(10));
        }
        if (count != null && count >= 3) {
            log.error("[P1] 对账差异连续 3 轮未收敛，voucherId={}，count={}", voucherId, count);
        }
    }

    private boolean isExhausted(Long voucherId) {
        String value = redis.opsForValue().get("reconcile:fail:" + voucherId);
        if (value == null) {
            return false;
        }
        try {
            return Integer.parseInt(value) >= 3;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private void clearFailure(Long voucherId) {
        redis.delete("reconcile:fail:" + voucherId);
    }

    private void saveSnapshot(Long voucherId, int initStock, int dbSold, int redisStock,
                              int inFlight, int diff, DiffType type, List<DiffItem> details) {
        ReconcileSnapshot snapshot = new ReconcileSnapshot();
        snapshot.setVoucherId(voucherId);
        snapshot.setStatTime(LocalDateTime.now());
        snapshot.setInitStock(initStock);
        snapshot.setDbSold(dbSold);
        snapshot.setRedisStock(redisStock);
        snapshot.setInFlight(inFlight);
        snapshot.setDiff(diff);
        snapshot.setDiffType(type == null ? null : type.name());
        if (!details.isEmpty()) {
            try {
                snapshot.setDetail(objectMapper.writeValueAsString(details));
            } catch (JsonProcessingException e) {
                log.warn("对账 detail 序列化失败，voucherId={}", voucherId, e);
            }
        }
        snapshotMapper.insert(snapshot);
    }

    private boolean tryLock(Long voucherId, String token) {
        Boolean locked = redis.opsForValue().setIfAbsent(
                "lock:reconcile:" + voucherId, token, Duration.ofSeconds(lockTtlSeconds));
        return Boolean.TRUE.equals(locked);
    }

    private void unlock(Long voucherId, String token) {
        try {
            redis.execute(UNLOCK_SCRIPT, List.of("lock:reconcile:" + voucherId), token);
        } catch (RuntimeException e) {
            log.warn("释放对账锁失败，voucherId={}", voucherId, e);
        }
    }

    private Pending parse(String member) {
        if (member == null) {
            return null;
        }
        int idx = member.indexOf(':');
        if (idx <= 0 || idx == member.length() - 1) {
            return null;
        }
        try {
            return new Pending(member,
                    Long.parseLong(member.substring(0, idx)),
                    Long.parseLong(member.substring(idx + 1)));
        } catch (NumberFormatException e) {
            log.warn("非法在途台账条目，跳过：{}", member);
            return null;
        }
    }

    private long zCard(String key) {
        Long size = redis.opsForZSet().zCard(key);
        return size == null ? 0 : size;
    }

    private int parseInt(String value) {
        if (value == null) {
            return 0;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private int value(Integer value) {
        return value == null ? 0 : value;
    }

    private record Pending(String member, Long userId, Long orderId) {
    }

    private enum Outcome {
        CONSISTENT, REPAIRED, DRIFTED, FROZEN, LINGERING, IN_FLIGHT, FAILED
    }
}