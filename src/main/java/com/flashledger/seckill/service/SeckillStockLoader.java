package com.flashledger.seckill.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flashledger.voucher.domain.SeckillVoucher;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.mapper.SeckillVoucherMapper;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 启动时把未结束秒杀券的库存写入 Redis，使用 SETNX，不覆盖已有值。
 */
@Component
@Profile("!test")
public class SeckillStockLoader implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SeckillStockLoader.class);

    private final SeckillVoucherMapper seckillVoucherMapper;
    private final VoucherMapper voucherMapper;
    private final StringRedisTemplate redis;

    public SeckillStockLoader(SeckillVoucherMapper seckillVoucherMapper,
                              VoucherMapper voucherMapper,
                              StringRedisTemplate redis) {
        this.seckillVoucherMapper = seckillVoucherMapper;
        this.voucherMapper = voucherMapper;
        this.redis = redis;
    }

    @Override
    public void run(ApplicationArguments args) {
        LocalDateTime now = LocalDateTime.now();
        List<SeckillVoucher> activities = seckillVoucherMapper.selectList(
                new LambdaQueryWrapper<SeckillVoucher>()
                        .gt(SeckillVoucher::getEndTime, now));

        int loaded = 0;
        for (SeckillVoucher activity : activities) {
            Voucher voucher = voucherMapper.selectById(activity.getVoucherId());
            if (voucher == null
                    || !Integer.valueOf(1).equals(voucher.getType())
                    || !Integer.valueOf(1).equals(voucher.getStatus())
                    || activity.getStock() == null) {
                continue;
            }
            long ttl = Duration.between(now, activity.getEndTime()).plusDays(1).getSeconds();
            if (ttl <= 0) {
                continue;
            }
            Boolean created = redis.opsForValue().setIfAbsent(
                    "seckill:stock:" + activity.getVoucherId(),
                    String.valueOf(activity.getStock()),
                    Duration.ofSeconds(ttl));
            if (Boolean.TRUE.equals(created)) {
                loaded++;
            }
        }
        log.info("秒杀库存初始化完成，新写入 {} 个库存 key", loaded);
    }
}