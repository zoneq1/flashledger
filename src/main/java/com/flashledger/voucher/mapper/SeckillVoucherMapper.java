package com.flashledger.voucher.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.voucher.domain.SeckillVoucher;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 秒杀券库存 Mapper。
 */
@Mapper
public interface SeckillVoucherMapper extends BaseMapper<SeckillVoucher> {

    /**
     * 按实际插入的订单数扣库存；库存不足时影响行数为 0。
     */
    @Update("UPDATE tb_seckill_voucher SET stock = stock - #{n}, sold = sold + #{n} "
            + "WHERE voucher_id = #{voucherId} AND stock >= #{n}")
    int decreaseStock(@Param("voucherId") Long voucherId, @Param("n") int n);
}