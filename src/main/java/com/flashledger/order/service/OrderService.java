package com.flashledger.order.service;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.infra.web.AuthContext;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.dto.OrderVO;
import com.flashledger.order.mapper.VoucherOrderMapper;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * 订单查询：数据库命中直接返回；未落库但 Redis 台账存在时返回 PENDING。
 */
@Service
public class OrderService {

    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final VoucherOrderMapper orderMapper;
    private final StringRedisTemplate redis;

    public OrderService(VoucherOrderMapper orderMapper, StringRedisTemplate redis) {
        this.orderMapper = orderMapper;
        this.redis = redis;
    }

    public OrderVO detail(Long orderId) {
        Long userId = AuthContext.getUserId();
        VoucherOrder order = orderMapper.selectById(orderId);
        if (order != null) {
            if (!userId.equals(order.getUserId())) {
                throw new BizException(ResultCode.FORBIDDEN);
            }
            return new OrderVO(
                    String.valueOf(order.getId()),
                    order.getVoucherId(),
                    statusText(order.getStatus()),
                    order.getAmount(),
                    format(order.getCreateTime()));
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
            return new OrderVO(
                    String.valueOf(orderId),
                    Long.valueOf(String.valueOf(voucherId)),
                    "PENDING",
                    new BigDecimal(String.valueOf(amount)),
                    formatEpoch(Long.parseLong(String.valueOf(createTime))));
        } catch (RuntimeException e) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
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