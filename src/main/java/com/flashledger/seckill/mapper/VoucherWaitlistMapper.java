package com.flashledger.seckill.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.seckill.domain.VoucherWaitlist;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 候补队列 Mapper：DB 为状态真源，Redis ZSet 仅承载排队顺序。
 */
@Mapper
public interface VoucherWaitlistMapper extends BaseMapper<VoucherWaitlist> {

    @Select("SELECT * FROM tb_voucher_waitlist WHERE voucher_id = #{voucherId} AND user_id = #{userId}")
    VoucherWaitlist selectByVoucherAndUser(@Param("voucherId") Long voucherId,
                                           @Param("userId") Long userId);

    @Insert("INSERT INTO tb_voucher_waitlist (voucher_id, user_id, status, create_time, update_time) "
            + "VALUES (#{voucherId}, #{userId}, 0, #{time}, #{time})")
    int insertWaiting(@Param("voucherId") Long voucherId,
                      @Param("userId") Long userId,
                      @Param("time") LocalDateTime time);

    @Update("UPDATE tb_voucher_waitlist SET status = 0, order_id = NULL, "
            + "create_time = #{time}, update_time = #{time} WHERE id = #{id} AND status IN (2, 3)")
    int rejoin(@Param("id") Long id, @Param("time") LocalDateTime time);

    @Update("UPDATE tb_voucher_waitlist SET status = 1, order_id = #{orderId}, update_time = #{time} "
            + "WHERE id = #{id} AND status = 0")
    int markConverted(@Param("id") Long id,
                      @Param("orderId") Long orderId,
                      @Param("time") LocalDateTime time);

    @Update("UPDATE tb_voucher_waitlist SET status = 2, update_time = #{time} "
            + "WHERE voucher_id = #{voucherId} AND user_id = #{userId} AND status = 0")
    int cancelWaiting(@Param("voucherId") Long voucherId,
                      @Param("userId") Long userId,
                      @Param("time") LocalDateTime time);

    @Update("UPDATE tb_voucher_waitlist SET status = 3, update_time = #{time} "
            + "WHERE voucher_id = #{voucherId} AND user_id = #{userId} AND status = 0")
    int expireWaitingByUser(@Param("voucherId") Long voucherId,
                            @Param("userId") Long userId,
                            @Param("time") LocalDateTime time);

    @Update("UPDATE tb_voucher_waitlist SET status = 3, update_time = #{time} "
            + "WHERE voucher_id = #{voucherId} AND status = 0")
    int expireWaitingByVoucher(@Param("voucherId") Long voucherId,
                               @Param("time") LocalDateTime time);

    @Select("SELECT * FROM tb_voucher_waitlist WHERE voucher_id = #{voucherId} AND status = 0 "
            + "ORDER BY create_time ASC, id ASC LIMIT #{limit}")
    List<VoucherWaitlist> selectWaiting(@Param("voucherId") Long voucherId,
                                        @Param("limit") int limit);

    @Select("SELECT DISTINCT voucher_id FROM tb_voucher_waitlist WHERE status = 0 "
            + "ORDER BY voucher_id LIMIT #{limit}")
    List<Long> selectWaitingVoucherIds(@Param("limit") int limit);
}
