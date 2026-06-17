package com.flashledger.seckill.service;

import com.flashledger.voucher.domain.SeckillVoucher;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.mapper.SeckillVoucherMapper;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

/**
 * 秒杀活动本地缓存：1 秒过期，避免每次请求查券表。
 */
@Component
public class SeckillActivityCache {

    private static final long TTL_MILLIS = 1000L;

    private final VoucherMapper voucherMapper;
    private final SeckillVoucherMapper seckillVoucherMapper;
    private final ConcurrentHashMap<Long, CacheEntry> cache = new ConcurrentHashMap<>();

    public SeckillActivityCache(VoucherMapper voucherMapper,
                                SeckillVoucherMapper seckillVoucherMapper) {
        this.voucherMapper = voucherMapper;
        this.seckillVoucherMapper = seckillVoucherMapper;
    }

    public SeckillActivity get(Long voucherId) {
        long now = System.currentTimeMillis();
        CacheEntry entry = cache.get(voucherId);
        if (entry != null && entry.expireAt() > now) {
            return entry.activity();
        }

        Voucher voucher = voucherMapper.selectById(voucherId);
        if (voucher == null
                || !Integer.valueOf(1).equals(voucher.getType())
                || !Integer.valueOf(1).equals(voucher.getStatus())) {
            return null;
        }
        SeckillVoucher seckill = seckillVoucherMapper.selectById(voucherId);
        if (seckill == null) {
            return null;
        }

        SeckillActivity activity = new SeckillActivity(
                voucher.getId(),
                voucher.getPayValue(),
                seckill.getBeginTime(),
                seckill.getEndTime());
        cache.put(voucherId, new CacheEntry(activity, now + TTL_MILLIS));
        return activity;
    }

    private record CacheEntry(SeckillActivity activity, long expireAt) {
    }
}