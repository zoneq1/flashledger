package com.flashledger.voucher.service;

import com.flashledger.voucher.mapper.VoucherMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 秒杀券过期处理：把已超过结束时间且仍在上架的秒杀券置为过期状态。
 */
@Service
public class VoucherExpireService {

    private final VoucherMapper voucherMapper;

    public VoucherExpireService(VoucherMapper voucherMapper) {
        this.voucherMapper = voucherMapper;
    }

    /**
     * 扫描并过期已结束的上架秒杀券，返回本次状态变更条数。
     */
    public int expire() {
        return voucherMapper.expireSeckill(LocalDateTime.now());
    }
}
