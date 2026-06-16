package com.flashledger.voucher.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.voucher.domain.Voucher;
import org.apache.ibatis.annotations.Mapper;

/**
 * 代金券 Mapper。
 */
@Mapper
public interface VoucherMapper extends BaseMapper<Voucher> {
}