package com.flashledger.seckill.service;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.seckill.domain.VoucherWaitlist;
import com.flashledger.seckill.dto.SeckillResponse;
import com.flashledger.seckill.dto.WaitlistVO;
import com.flashledger.seckill.mapper.VoucherWaitlistMapper;
import com.flashledger.user.service.PurchaseGuard;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/**
 * 秒杀候补队列：售罄后按入队顺序兜底，库存释放时通过原秒杀预扣链路生成待支付订单。
 * <p>DB 为状态真源，Redis ZSet 仅承载排队顺序；ZSet 丢失时从 DB 重建。</p>
 */
@Service
public class WaitlistService {

    private static final Logger log = LoggerFactory.getLogger(WaitlistService.class);

    private static final String QUEUE_PREFIX = "seckill:wait:";
    private static final String LOCK_PREFIX = "lock:waitlist:";
    private static final long LOCK_TTL_SECONDS = 30;
    private static final int PROMOTE_LIMIT = 100;
    private static final int REBUILD_LIMIT = 10000;

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>();

    static {
        UNLOCK_SCRIPT.setScriptText(
                "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end");
        UNLOCK_SCRIPT.setResultType(Long.class);
    }

    private final VoucherWaitlistMapper waitlistMapper;
    private final VoucherOrderMapper orderMapper;
    private final VoucherMapper voucherMapper;
    private final SeckillService seckillService;
    private final PurchaseGuard purchaseGuard;
    private final StringRedisTemplate redis;

    public WaitlistService(VoucherWaitlistMapper waitlistMapper,
                           VoucherOrderMapper orderMapper,
                           VoucherMapper voucherMapper,
                           SeckillService seckillService,
                           PurchaseGuard purchaseGuard,
                           StringRedisTemplate redis) {
        this.waitlistMapper = waitlistMapper;
        this.orderMapper = orderMapper;
        this.voucherMapper = voucherMapper;
        this.seckillService = seckillService;
        this.purchaseGuard = purchaseGuard;
        this.redis = redis;
    }

    /**
     * 加入候补：仅活动进行中且 Redis 库存为 0 时可入队。
     */
    public WaitlistVO join(Long voucherId) {
        Long userId = AuthContext.getUserId();
        purchaseGuard.requirePurchaser(userId);
        requireJoinable(voucherId);

        Long stock = readStock(voucherId);
        if (stock == null) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "活动库存未就绪");
        }
        if (stock > 0) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "当前有库存，请直接抢购");
        }
        if (orderMapper.selectByBuyerKey(buyerKey(userId, voucherId)) != null) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "已购买过该券，不可候补");
        }

        VoucherWaitlist row = waitlistMapper.selectByVoucherAndUser(voucherId, userId);
        LocalDateTime now = LocalDateTime.now();
        if (row == null) {
            try {
                waitlistMapper.insertWaiting(voucherId, userId, now);
            } catch (DuplicateKeyException e) {
                // 并发重复入队，后续按最新行返回
            }
        } else if (Integer.valueOf(1).equals(row.getStatus())) {
            return toVo(voucherId, userId, row);
        } else if (Integer.valueOf(2).equals(row.getStatus()) || Integer.valueOf(3).equals(row.getStatus())) {
            waitlistMapper.rejoin(row.getId(), now);
        }

        row = waitlistMapper.selectByVoucherAndUser(voucherId, userId);
        if (row == null || !Integer.valueOf(0).equals(row.getStatus())) {
            return toVo(voucherId, userId, row);
        }
        ensureQueue(voucherId);
        redis.opsForZSet().add(queueKey(voucherId), String.valueOf(userId), score(row.getCreateTime()));
        return toVo(voucherId, userId, row);
    }

    /**
     * 查询当前用户的候补状态与排队名次。
     */
    public WaitlistVO status(Long voucherId) {
        Long userId = AuthContext.getUserId();
        purchaseGuard.requirePurchaser(userId);
        VoucherWaitlist row = waitlistMapper.selectByVoucherAndUser(voucherId, userId);
        ensureQueue(voucherId);
        return toVo(voucherId, userId, row);
    }

    /**
     * 退出候补：仅候补中可退出，已递补状态原样返回；与递补互斥。
     */
    public WaitlistVO leave(Long voucherId) {
        Long userId = AuthContext.getUserId();
        purchaseGuard.requirePurchaser(userId);
        String token = UUID.randomUUID().toString();
        if (!acquireLock(voucherId, token)) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED, "候补队列处理中，请稍后重试");
        }
        try {
            VoucherWaitlist row = waitlistMapper.selectByVoucherAndUser(voucherId, userId);
            if (row != null && Integer.valueOf(0).equals(row.getStatus())) {
                waitlistMapper.cancelWaiting(voucherId, userId, LocalDateTime.now());
                redis.opsForZSet().remove(queueKey(voucherId), String.valueOf(userId));
                row = waitlistMapper.selectByVoucherAndUser(voucherId, userId);
            }
            return toVo(voucherId, userId, row);
        } finally {
            releaseLock(voucherId, token);
        }
    }

    /**
     * 定时兜底：扫描仍有候补中用户的券并尝试递补。
     */
    public int promoteAll() {
        List<Long> voucherIds = waitlistMapper.selectWaitingVoucherIds(100);
        int total = 0;
        for (Long voucherId : voucherIds) {
            try {
                total += promote(voucherId);
            } catch (Exception e) {
                log.error("候补递补任务异常 voucherId={}", voucherId, e);
            }
        }
        return total;
    }

    /**
     * 尝试为指定券递补，返回本轮成功递补人数。
     */
    public int promote(Long voucherId) {
        String token = UUID.randomUUID().toString();
        if (!acquireLock(voucherId, token)) {
            return 0;
        }
        try {
            return promoteLocked(voucherId);
        } finally {
            releaseLock(voucherId, token);
        }
    }

    private int promoteLocked(Long voucherId) {
        Voucher voucher = voucherMapper.selectById(voucherId);
        LocalDateTime now = LocalDateTime.now();
        if (voucher == null || !Integer.valueOf(1).equals(voucher.getType())
                || !Integer.valueOf(1).equals(voucher.getStatus())
                || voucher.getBeginTime() == null || voucher.getEndTime() == null) {
            expireQueue(voucherId, now);
            return 0;
        }
        if (now.isBefore(voucher.getBeginTime())) {
            return 0;
        }
        if (now.isAfter(voucher.getEndTime())) {
            expireQueue(voucherId, now);
            return 0;
        }

        ensureQueue(voucherId);
        String key = queueKey(voucherId);
        int promoted = 0;
        for (int i = 0; i < PROMOTE_LIMIT; i++) {
            Long stock = readStock(voucherId);
            if (stock == null || stock <= 0) {
                break;
            }
            ZSetOperations.TypedTuple<String> tuple = redis.opsForZSet().popMin(key);
            if (tuple == null || tuple.getValue() == null) {
                break;
            }
            Long userId = parseLong(tuple.getValue());
            if (userId == null) {
                continue;
            }
            VoucherWaitlist row = waitlistMapper.selectByVoucherAndUser(voucherId, userId);
            if (row == null || !Integer.valueOf(0).equals(row.getStatus())) {
                continue;
            }
            VoucherOrder existing = orderMapper.selectByBuyerKey(buyerKey(userId, voucherId));
            if (existing != null) {
                waitlistMapper.markConverted(row.getId(), existing.getId(), LocalDateTime.now());
                continue;
            }
            try {
                SeckillResponse response = seckillService.seckill(voucherId, userId);
                int changed = waitlistMapper.markConverted(row.getId(),
                        Long.valueOf(response.orderId()), LocalDateTime.now());
                if (changed == 0) {
                    log.warn("候补递补成功但候补状态已变化 voucherId={} userId={} orderId={}",
                            voucherId, userId, response.orderId());
                } else {
                    promoted++;
                    log.info("候补递补成功 voucherId={} userId={} orderId={}",
                            voucherId, userId, response.orderId());
                }
            } catch (BizException e) {
                if (e.getResultCode() == ResultCode.STOCK_EXHAUSTED) {
                    // 库存被并发抢走或活动已结束：恢复原排队时间，等待下一轮递补
                    redis.opsForZSet().add(key, String.valueOf(userId), score(row.getCreateTime()));
                    break;
                }
                waitlistMapper.expireWaitingByUser(voucherId, userId, LocalDateTime.now());
                log.warn("候补递补跳过 voucherId={} userId={} code={} msg={}",
                        voucherId, userId, e.getResultCode().getCode(), e.getMessage());
            } catch (RuntimeException e) {
                redis.opsForZSet().add(key, String.valueOf(userId), score(row.getCreateTime()));
                log.error("候补递补异常，稍后重试 voucherId={} userId={}", voucherId, userId, e);
                break;
            }
        }
        return promoted;
    }

    private void requireJoinable(Long voucherId) {
        Voucher voucher = voucherMapper.selectById(voucherId);
        if (voucher == null || !Integer.valueOf(1).equals(voucher.getType())) {
            throw new BizException(ResultCode.NOT_FOUND, "券不存在或不是秒杀券");
        }
        LocalDateTime now = LocalDateTime.now();
        if (!Integer.valueOf(1).equals(voucher.getStatus())
                || voucher.getBeginTime() == null || voucher.getEndTime() == null
                || now.isBefore(voucher.getBeginTime()) || now.isAfter(voucher.getEndTime())) {
            throw new BizException(ResultCode.STOCK_EXHAUSTED, "秒杀未开始或已结束");
        }
    }

    private void ensureQueue(Long voucherId) {
        String key = queueKey(voucherId);
        if (Boolean.TRUE.equals(redis.hasKey(key))) {
            return;
        }
        List<VoucherWaitlist> waiting = waitlistMapper.selectWaiting(voucherId, REBUILD_LIMIT);
        for (VoucherWaitlist item : waiting) {
            redis.opsForZSet().add(key, String.valueOf(item.getUserId()), score(item.getCreateTime()));
        }
    }

    private void expireQueue(Long voucherId, LocalDateTime now) {
        int changed = waitlistMapper.expireWaitingByVoucher(voucherId, now);
        redis.delete(queueKey(voucherId));
        if (changed > 0) {
            log.info("候补队列已过期清理 voucherId={} count={}", voucherId, changed);
        }
    }

    private WaitlistVO toVo(Long voucherId, Long userId, VoucherWaitlist row) {
        String key = queueKey(voucherId);
        Long waitingCount = redis.opsForZSet().zCard(key);
        if (waitingCount == null) {
            waitingCount = 0L;
        }
        if (row == null) {
            return new WaitlistVO("NONE", null, waitingCount, null);
        }
        if (Integer.valueOf(0).equals(row.getStatus())) {
            Long rank = redis.opsForZSet().rank(key, String.valueOf(userId));
            if (rank == null) {
                redis.opsForZSet().add(key, String.valueOf(userId), score(row.getCreateTime()));
                rank = redis.opsForZSet().rank(key, String.valueOf(userId));
            }
            return new WaitlistVO("WAITING", rank == null ? null : rank + 1, waitingCount, null);
        }
        if (Integer.valueOf(1).equals(row.getStatus())) {
            return new WaitlistVO("CONVERTED", null, waitingCount,
                    row.getOrderId() == null ? null : String.valueOf(row.getOrderId()));
        }
        if (Integer.valueOf(2).equals(row.getStatus())) {
            return new WaitlistVO("CANCELLED", null, waitingCount, null);
        }
        if (Integer.valueOf(3).equals(row.getStatus())) {
            return new WaitlistVO("EXPIRED", null, waitingCount, null);
        }
        return new WaitlistVO("NONE", null, waitingCount, null);
    }

    private boolean acquireLock(Long voucherId, String token) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(
                LOCK_PREFIX + voucherId, token, Duration.ofSeconds(LOCK_TTL_SECONDS)));
    }

    private void releaseLock(Long voucherId, String token) {
        try {
            redis.execute(UNLOCK_SCRIPT, List.of(LOCK_PREFIX + voucherId), token);
        } catch (Exception e) {
            log.warn("候补锁释放失败 voucherId={}", voucherId, e);
        }
    }

    private Long readStock(Long voucherId) {
        String value = redis.opsForValue().get("seckill:stock:" + voucherId);
        if (value == null) {
            return null;
        }
        return parseLong(value);
    }

    private Long parseLong(String value) {
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String queueKey(Long voucherId) {
        return QUEUE_PREFIX + voucherId;
    }

    private String buyerKey(Long userId, Long voucherId) {
        return userId + ":" + voucherId;
    }

    private double score(LocalDateTime time) {
        return time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}
