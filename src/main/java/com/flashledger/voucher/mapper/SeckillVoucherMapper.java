package com.flashledger.voucher.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.voucher.domain.SeckillVoucher;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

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

    /**
     * 超时取消回补库存：库存 +1、占用数 -1。
     */
    @Update("UPDATE tb_seckill_voucher SET stock = stock + 1, sold = sold - 1 "
            + "WHERE voucher_id = #{voucherId} AND sold > 0")
    int restoreStock(@Param("voucherId") Long voucherId);

    /**
     * 查询仍可能留在途台账的券：结束时间在 since 之后。
     * 在途台账 TTL 为活动结束 + 1 天，因此 since 取当前时间前 1 天即可覆盖。
     */
    @Select("SELECT voucher_id FROM tb_seckill_voucher WHERE end_time > #{since}")
    List<Long> selectRetryableVoucherIds(@Param("since") LocalDateTime since);
}
