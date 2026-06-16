package com.flashledger.voucher.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.voucher.domain.SeckillVoucher;
import org.apache.ibatis.annotations.Mapper;

/**
 * 秒杀券库存 Mapper。
 */
@Mapper
public interface SeckillVoucherMapper extends BaseMapper<SeckillVoucher> {
}