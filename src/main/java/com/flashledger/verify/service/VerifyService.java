package com.flashledger.verify.service;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.outbox.OutboxService;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.user.domain.User;
import com.flashledger.user.mapper.UserMapper;
import com.flashledger.verify.dto.VerifyRequest;
import com.flashledger.verify.dto.VerifyVO;
import com.flashledger.verify.mapper.VerifyMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 券核销服务：管理员校验、Redis 预占、DB CAS 2→3、同事务写 SETTLE 本地消息。
 */
@Service
public class VerifyService {

    private static final int ADMIN_ROLE = 1;
    private static final int MERCHANT_ROLE = 2;
    private static final int STATUS_USED = 3;
    private static final int STATUS_PAID = 2;
    private static final String PREEMPT_KEY_PREFIX = "seckill:verify:used:";
    private static final String BIZ_TYPE_SETTLE = "SETTLE";
    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * 核销预占脚本：同一券码只放一个请求进入 DB。
     */
    private static final DefaultRedisScript<Long> VERIFY_SCRIPT = new DefaultRedisScript<>();

    static {
        VERIFY_SCRIPT.setLocation(new ClassPathResource("lua/verify.lua"));
        VERIFY_SCRIPT.setResultType(Long.class);
    }

    private final UserMapper userMapper;
    private final VerifyMapper verifyMapper;
    private final OutboxService outboxService;
    private final StringRedisTemplate redis;
    private final TransactionTemplate transactionTemplate;

    public VerifyService(UserMapper userMapper,
                         VerifyMapper verifyMapper,
                         OutboxService outboxService,
                         StringRedisTemplate redis,
                         TransactionTemplate transactionTemplate) {
        this.userMapper = userMapper;
        this.verifyMapper = verifyMapper;
        this.outboxService = outboxService;
        this.redis = redis;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * 核销入口：管理员或绑定该店铺的商户；校验券归属 → 预占券码 → 事务内 CAS + 写 SETTLE 消息。
     */
    public VerifyVO verify(VerifyRequest request) {
        requireVerifier(request.shopId());

        VoucherOrder order = verifyMapper.selectByVerifyCode(request.verifyCode());
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        Long shopId = verifyMapper.selectShopIdByVoucherId(order.getVoucherId());
        if (shopId == null || !shopId.equals(request.shopId())) {
            throw new BizException(ResultCode.VOUCHER_NOT_OWNED);
        }

        String preemptKey = PREEMPT_KEY_PREFIX + request.verifyCode();
        Long preempted = redis.execute(VERIFY_SCRIPT, List.of(preemptKey),
                String.valueOf(order.getId()));
        if (!Long.valueOf(1L).equals(preempted)) {
            throw statusException(verifyMapper.selectStatus(order.getId()));
        }

        LocalDateTime useTime = LocalDateTime.now();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("orderId", String.valueOf(order.getId()));
        payload.put("shopId", shopId);
        payload.put("voucherId", order.getVoucherId());
        payload.put("amount", order.getAmount());
        payload.put("useTime", useTime.format(FORMATTER));

        boolean done;
        try {
            done = Boolean.TRUE.equals(transactionTemplate.execute(status -> {
                int affected = verifyMapper.verifyIfPaid(order.getId(), useTime);
                if (affected == 0) {
                    return false;
                }
                outboxService.save(BIZ_TYPE_SETTLE, String.valueOf(order.getId()), payload);
                return true;
            }));
        } catch (RuntimeException e) {
            // 事务回滚时释放预占，允许重试；避免把券码锁到 7 天过期
            redis.delete(preemptKey);
            throw e;
        }
        if (!done) {
            redis.delete(preemptKey);
            throw statusException(verifyMapper.selectStatus(order.getId()));
        }

        return new VerifyVO(String.valueOf(order.getId()), STATUS_USED, useTime.format(FORMATTER));
    }

    /**
     * 管理员可核销任意店铺；商户仅可核销绑定店铺；普通用户拒绝。
     */
    private void requireVerifier(Long shopId) {
        Long userId = AuthContext.getUserId();
        if (userId == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(ResultCode.UNAUTHORIZED);
        }
        if (Integer.valueOf(ADMIN_ROLE).equals(user.getRole())) {
            return;
        }
        if (Integer.valueOf(MERCHANT_ROLE).equals(user.getRole())
                && Integer.valueOf(1).equals(user.getStatus())
                && user.getShopId() != null
                && user.getShopId().equals(shopId)) {
            return;
        }
        throw new BizException(ResultCode.FORBIDDEN);
    }

    private BizException statusException(Integer status) {
        if (Integer.valueOf(STATUS_USED).equals(status)) {
            return new BizException(ResultCode.ALREADY_VERIFIED);
        }
        if (Integer.valueOf(STATUS_PAID).equals(status)) {
            return new BizException(ResultCode.VERIFY_PROCESSING);
        }
        return new BizException(ResultCode.STATUS_NOT_ALLOWED, "仅已支付订单可核销");
    }
}
