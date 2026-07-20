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

    private final VoucherMapper voucherMapper;
    private final SeckillVoucherMapper seckillVoucherMapper;
    private final ShopMapper shopMapper;
    private final VoucherBloom voucherBloom;
    private final VoucherCache voucherCache;

    public VoucherService(VoucherMapper voucherMapper,
                          SeckillVoucherMapper seckillVoucherMapper,
                          ShopMapper shopMapper,
                          VoucherBloom voucherBloom,
                          VoucherCache voucherCache) {
        this.voucherMapper = voucherMapper;
        this.seckillVoucherMapper = seckillVoucherMapper;
        this.shopMapper = shopMapper;
        this.voucherBloom = voucherBloom;
        this.voucherCache = voucherCache;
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
        return detail;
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