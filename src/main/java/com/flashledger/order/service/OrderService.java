package com.flashledger.order.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.dto.OrderPageVO;
import com.flashledger.order.dto.OrderVO;
import com.flashledger.order.mapper.VoucherOrderMapper;
import com.flashledger.shop.domain.Shop;
import com.flashledger.shop.mapper.ShopMapper;
import com.flashledger.user.service.PurchaseGuard;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 订单查询：数据库命中直接返回；未落库但 Redis 台账存在时返回 PENDING。
 */
@Service
public class OrderService {

    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final char[] VERIFY_CODE_CHARS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".toCharArray();

    private final VoucherOrderMapper orderMapper;
    private final VoucherMapper voucherMapper;
    private final ShopMapper shopMapper;
    private final StringRedisTemplate redis;
    private final TimeoutService timeoutService;
    private final PurchaseGuard purchaseGuard;
    private final SecureRandom random = new SecureRandom();

    public OrderService(VoucherOrderMapper orderMapper,
                        VoucherMapper voucherMapper,
                        ShopMapper shopMapper,
                        StringRedisTemplate redis,
                        TimeoutService timeoutService,
                        PurchaseGuard purchaseGuard) {
        this.orderMapper = orderMapper;
        this.voucherMapper = voucherMapper;
        this.shopMapper = shopMapper;
        this.redis = redis;
        this.timeoutService = timeoutService;
        this.purchaseGuard = purchaseGuard;
    }

    public OrderPageVO page(int pageNo, int size, Integer status) {
        Long userId = AuthContext.getUserId();
        int safePage = Math.max(pageNo, 1);
        int safeSize = Math.min(Math.max(size, 1), 100);

        LambdaQueryWrapper<VoucherOrder> wrapper = new LambdaQueryWrapper<VoucherOrder>()
                .eq(VoucherOrder::getUserId, userId)
                .ne(VoucherOrder::getStatus, 0)
                .orderByDesc(VoucherOrder::getCreateTime)
                .orderByDesc(VoucherOrder::getId);
        if (status != null) {
            wrapper.eq(VoucherOrder::getStatus, status);
        }

        Page<VoucherOrder> result = orderMapper.selectPage(new Page<>(safePage, safeSize), wrapper);
        List<VoucherOrder> rows = result.getRecords();
        if (rows.isEmpty()) {
            return new OrderPageVO(List.of(), result.getTotal());
        }

        Set<Long> voucherIds = rows.stream()
                .map(VoucherOrder::getVoucherId)
                .collect(Collectors.toSet());
        Map<Long, Voucher> vouchers = voucherMapper.selectBatchIds(voucherIds).stream()
                .collect(Collectors.toMap(Voucher::getId, Function.identity()));
        Set<Long> shopIds = vouchers.values().stream()
                .map(Voucher::getShopId)
                .collect(Collectors.toSet());
        Map<Long, Shop> shops = shopIds.isEmpty()
                ? Map.of()
                : shopMapper.selectBatchIds(shopIds).stream()
                        .collect(Collectors.toMap(Shop::getId, Function.identity()));

        List<OrderVO> records = rows.stream()
                .map(order -> {
                    Voucher voucher = vouchers.get(order.getVoucherId());
                    Shop shop = voucher == null ? null : shops.get(voucher.getShopId());
                    return toVO(order, voucher, shop);
                })
                .toList();
        return new OrderPageVO(records, result.getTotal());
    }

    public OrderVO detail(Long orderId) {
        Long userId = AuthContext.getUserId();
        VoucherOrder order = orderMapper.selectById(orderId);
        if (order != null) {
            if (!userId.equals(order.getUserId())) {
                throw new BizException(ResultCode.FORBIDDEN);
            }
            Voucher voucher = voucherMapper.selectById(order.getVoucherId());
            Shop shop = voucher == null ? null : shopMapper.selectById(voucher.getShopId());
            return toVO(order, voucher, shop);
        }

        Map<Object, Object> meta = redis.opsForHash()
                .entries("seckill:order:meta:" + orderId);
        if (meta.isEmpty()) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        if (!String.valueOf(userId).equals(String.valueOf(meta.get("userId")))) {
            throw new BizException(ResultCode.FORBIDDEN);
        }

        Object voucherId = meta.get("voucherId");
        Object amount = meta.get("amount");
        Object createTime = meta.get("createTime");
        if (voucherId == null || amount == null || createTime == null) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        try {
            Long voucherIdValue = Long.valueOf(String.valueOf(voucherId));
            Voucher voucher = voucherMapper.selectById(voucherIdValue);
            Shop shop = voucher == null ? null : shopMapper.selectById(voucher.getShopId());
            return new OrderVO(
                    String.valueOf(orderId),
                    voucherIdValue,
                    voucher == null ? "券 #" + voucherIdValue : voucher.getTitle(),
                    shop == null ? "" : shop.getName(),
                    "PENDING",
                    new BigDecimal(String.valueOf(amount)),
                    formatEpoch(Long.parseLong(String.valueOf(createTime))),
                    null,
                    null,
                    null);
        } catch (RuntimeException e) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
    }

    /**
     * 模拟支付：仅本人待支付订单可支付；已支付幂等返回原券码。
     */
    public OrderVO pay(Long orderId) {
        VoucherOrder order = requireOwned(orderId);
        purchaseGuard.requirePurchaser(AuthContext.getUserId());
        if (Integer.valueOf(2).equals(order.getStatus())) {
            return toVO(order);
        }
        if (!Integer.valueOf(1).equals(order.getStatus())) {
            throw new BizException(ResultCode.STATUS_NOT_ALLOWED);
        }

        for (int attempt = 0; attempt < 3; attempt++) {
            String verifyCode = newVerifyCode();
            try {
                int rows = orderMapper.payIfPending(
                        orderId, order.getUserId(), LocalDateTime.now(), verifyCode);
                if (rows == 1) {
                    return toVO(requireExisting(orderId));
                }
                VoucherOrder latest = requireExisting(orderId);
                if (Integer.valueOf(2).equals(latest.getStatus())) {
                    return toVO(latest);
                }
                throw new BizException(ResultCode.STATUS_NOT_ALLOWED);
            } catch (DuplicateKeyException e) {
                // 券码唯一键冲突，换一个码重试；三次仍冲突按系统异常处理
            }
        }
        throw new BizException(ResultCode.SYSTEM_ERROR);
    }

    /**
     * 主动取消：仅本人待支付订单可取消；已取消幂等返回。
     */
    public OrderVO cancel(Long orderId) {
        requireOwned(orderId);
        TimeoutService.CancelOutcome outcome = timeoutService.cancel(orderId);
        return switch (outcome) {
            case CANCELED, ALREADY_CANCELED -> toVO(requireExisting(orderId));
            case NOT_CANCELABLE -> throw new BizException(ResultCode.STATUS_NOT_ALLOWED);
            case MISSING -> throw new BizException(ResultCode.NOT_FOUND);
        };
    }

    private VoucherOrder requireOwned(Long orderId) {
        VoucherOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        if (!AuthContext.getUserId().equals(order.getUserId())) {
            throw new BizException(ResultCode.FORBIDDEN);
        }
        return order;
    }

    private VoucherOrder requireExisting(Long orderId) {
        VoucherOrder order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        return order;
    }

    private OrderVO toVO(VoucherOrder order) {
        Voucher voucher = voucherMapper.selectById(order.getVoucherId());
        Shop shop = voucher == null ? null : shopMapper.selectById(voucher.getShopId());
        return toVO(order, voucher, shop);
    }

    private String newVerifyCode() {
        StringBuilder builder = new StringBuilder(12);
        for (int i = 0; i < 12; i++) {
            builder.append(VERIFY_CODE_CHARS[random.nextInt(VERIFY_CODE_CHARS.length)]);
        }
        return builder.toString();
    }

    private OrderVO toVO(VoucherOrder order, Voucher voucher, Shop shop) {
        return new OrderVO(
                String.valueOf(order.getId()),
                order.getVoucherId(),
                voucher == null ? "券 #" + order.getVoucherId() : voucher.getTitle(),
                shop == null ? "" : shop.getName(),
                statusText(order.getStatus()),
                order.getAmount(),
                format(order.getCreateTime()),
                format(order.getPayTime()),
                format(order.getUseTime()),
                order.getVerifyCode());
    }

    private String statusText(Integer status) {
        int value = status == null ? 0 : status;
        return switch (value) {
            case 1 -> "PENDING";
            case 2 -> "PAID";
            case 3 -> "USED";
            case 4 -> "CANCELLED";
            case 5 -> "REFUND";
            case 6 -> "REFUNDED";
            default -> "UNKNOWN";
        };
    }

    private String format(LocalDateTime time) {
        return time == null ? null : time.format(FORMATTER);
    }

    private String formatEpoch(long epochMillis) {
        return Instant.ofEpochMilli(epochMillis)
                .atZone(ZoneId.systemDefault())
                .format(FORMATTER);
    }
}