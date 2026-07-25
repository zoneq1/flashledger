package com.flashledger.voucher.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.shop.domain.Shop;
import com.flashledger.shop.mapper.ShopMapper;
import com.flashledger.voucher.domain.SeckillVoucher;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.dto.VoucherDetailVO;
import com.flashledger.voucher.dto.VoucherVO;
import com.flashledger.voucher.mapper.SeckillVoucherMapper;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 券只读服务：列表直接查库，详情走布隆过滤器 + 逻辑过期缓存。
 */
@Service
public class VoucherService {

    private static final Logger log = LoggerFactory.getLogger(VoucherService.class);

    private static final String SECKILL_STOCK_KEY_PREFIX = "seckill:stock:";

    private final VoucherMapper voucherMapper;
    private final SeckillVoucherMapper seckillVoucherMapper;
    private final ShopMapper shopMapper;
    private final VoucherBloom voucherBloom;
    private final VoucherCache voucherCache;
    private final StringRedisTemplate redis;

    public VoucherService(VoucherMapper voucherMapper,
                          SeckillVoucherMapper seckillVoucherMapper,
                          ShopMapper shopMapper,
                          VoucherBloom voucherBloom,
                          VoucherCache voucherCache,
                          StringRedisTemplate redis) {
        this.voucherMapper = voucherMapper;
        this.seckillVoucherMapper = seckillVoucherMapper;
        this.shopMapper = shopMapper;
        this.voucherBloom = voucherBloom;
        this.voucherCache = voucherCache;
        this.redis = redis;
    }

    public List<VoucherVO> listByShop(Long shopId) {
        if (shopId == null) {
            throw new BizException(ResultCode.PARAM_INVALID, "shopId 不能为空");
        }
        LocalDateTime now = LocalDateTime.now();
        List<Voucher> vouchers = voucherMapper.selectList(
                new LambdaQueryWrapper<Voucher>()
                        .eq(Voucher::getShopId, shopId)
                        .eq(Voucher::getStatus, 1)
                        .gt(Voucher::getEndTime, now)
                        .orderByAsc(Voucher::getId));
        if (vouchers.isEmpty()) {
            return List.of();
        }

        Shop shop = shopMapper.selectById(shopId);
        List<Long> ids = vouchers.stream().map(Voucher::getId).toList();
        Map<Long, SeckillVoucher> seckillMap = seckillVoucherMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(SeckillVoucher::getVoucherId, Function.identity()));

        return vouchers.stream()
                .map(voucher -> toVO(voucher, shop, seckillMap.get(voucher.getId())))
                .toList();
    }

    public VoucherDetailVO detail(Long id) {
        if (!voucherBloom.mightContain(id)) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        VoucherDetailVO detail = voucherCache.get(id, this::loadDetail);
        if (detail == null) {
            throw new BizException(ResultCode.NOT_FOUND);
        }
        if (!Integer.valueOf(1).equals(detail.type())) {
            return detail;
        }
        // 秒杀券的券面信息可以走缓存，但库存与已售必须以 Redis 预扣键为准
        try {
            String value = redis.opsForValue().get(SECKILL_STOCK_KEY_PREFIX + id);
            if (value == null) {
                return detail;
            }
            int liveStock = Math.max(0, Integer.parseInt(value.trim()));
            int total = detail.total() == null ? 0 : detail.total();
            int liveSold = Math.max(0, total - liveStock);
            return new VoucherDetailVO(
                    detail.id(),
                    detail.shopId(),
                    detail.shopName(),
                    detail.title(),
                    detail.subtitle(),
                    detail.price(),
                    detail.originalPrice(),
                    liveStock,
                    detail.total(),
                    liveSold,
                    detail.beginTime(),
                    detail.endTime(),
                    detail.tag(),
                    detail.cover(),
                    detail.notice(),
                    detail.type());
        } catch (RuntimeException e) {
            log.warn("读取秒杀实时库存失败，回落到详情缓存 voucherId={}", id, e);
            return detail;
        }
    }

    private VoucherDetailVO loadDetail(Long id) {
        Voucher voucher = voucherMapper.selectById(id);
        if (voucher == null) {
            return null;
        }
        SeckillVoucher seckill = seckillVoucherMapper.selectById(id);
        Shop shop = shopMapper.selectById(voucher.getShopId());
        return toDetail(voucher, shop, seckill);
    }

    private VoucherVO toVO(Voucher voucher, Shop shop, SeckillVoucher seckill) {
        return new VoucherVO(
                voucher.getId(),
                voucher.getShopId(),
                shop == null ? "" : shop.getName(),
                voucher.getTitle(),
                voucher.getSubTitle(),
                voucher.getPayValue(),
                voucher.getActualValue(),
                stockOf(voucher, seckill),
                totalOf(voucher, seckill),
                soldOf(voucher, seckill),
                voucher.getBeginTime(),
                voucher.getEndTime(),
                tagOf(voucher),
                coverOf(voucher),
                voucher.getType());
    }

    private VoucherDetailVO toDetail(Voucher voucher, Shop shop, SeckillVoucher seckill) {
        return new VoucherDetailVO(
                voucher.getId(),
                voucher.getShopId(),
                shop == null ? "" : shop.getName(),
                voucher.getTitle(),
                voucher.getSubTitle(),
                voucher.getPayValue(),
                voucher.getActualValue(),
                stockOf(voucher, seckill),
                totalOf(voucher, seckill),
                soldOf(voucher, seckill),
                voucher.getBeginTime(),
                voucher.getEndTime(),
                tagOf(voucher),
                coverOf(voucher),
                voucher.getRules(),
                voucher.getType());
    }

    private String tagOf(Voucher voucher) {
        return Integer.valueOf(1).equals(voucher.getType()) ? "限时秒杀" : "代金券";
    }

    private String coverOf(Voucher voucher) {
        return "cover-" + ((voucher.getId() - 1) % 4 + 1);
    }

    private Integer stockOf(Voucher voucher, SeckillVoucher seckill) {
        if (isOrdinary(voucher)) {
            return valueOf(voucher.getStock());
        }
        return seckill == null ? 0 : valueOf(seckill.getStock());
    }

    private Integer totalOf(Voucher voucher, SeckillVoucher seckill) {
        if (isOrdinary(voucher)) {
            return valueOf(voucher.getStock()) + valueOf(voucher.getSold());
        }
        return seckill == null ? 0 : valueOf(seckill.getInitStock());
    }

    private Integer soldOf(Voucher voucher, SeckillVoucher seckill) {
        if (isOrdinary(voucher)) {
            return valueOf(voucher.getSold());
        }
        return seckill == null ? 0 : valueOf(seckill.getSold());
    }

    private boolean isOrdinary(Voucher voucher) {
        return Integer.valueOf(0).equals(voucher.getType());
    }

    private int valueOf(Integer value) {
        return value == null ? 0 : value;
    }
}