package com.flashledger.verify.mapper;

import com.flashledger.order.domain.VoucherOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 核销 Mapper：只读查订单/券归属，状态变更走 CAS。
 */
@Mapper
public interface VerifyMapper {

    /**
     * 按券码查订单，券码全局唯一。
     */
    @Select("SELECT id, user_id, voucher_id, amount, status, verify_code "
            + "FROM tb_voucher_order WHERE verify_code = #{verifyCode}")
    VoucherOrder selectByVerifyCode(@Param("verifyCode") String verifyCode);

    /**
     * 查询券所属商户，券不存在或未绑定商户时返回 null。
     */
    @Select("SELECT shop_id FROM tb_voucher WHERE id = #{voucherId}")
    Long selectShopIdByVoucherId(@Param("voucherId") Long voucherId);

    /**
     * 查询订单当前状态，用于失败后重查裁决。
     */
    @Select("SELECT status FROM tb_voucher_order WHERE id = #{orderId}")
    Integer selectStatus(@Param("orderId") Long orderId);

    /**
     * 核销状态 CAS：仅已支付订单可改为已核销。
     */
    @Update("UPDATE tb_voucher_order SET status = 3, use_time = #{useTime} "
            + "WHERE id = #{orderId} AND status = 2")
    int verifyIfPaid(@Param("orderId") Long orderId,
                     @Param("useTime") LocalDateTime useTime);
}
