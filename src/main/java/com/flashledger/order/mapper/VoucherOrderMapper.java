package com.flashledger.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.order.domain.VoucherOrder;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单 Mapper，批量插入使用 INSERT IGNORE 处理重复消息。
 */
@Mapper
public interface VoucherOrderMapper extends BaseMapper<VoucherOrder> {

    @Insert("<script>"
            + "INSERT IGNORE INTO tb_voucher_order "
            + "(id, user_id, voucher_id, amount, status, create_time) VALUES "
            + "<foreach collection='list' item='item' separator=','>"
            + "(#{item.id}, #{item.userId}, #{item.voucherId}, #{item.amount}, #{item.status}, #{item.createTime})"
            + "</foreach>"
            + "</script>")
    int insertIgnoreBatch(@Param("list") List<VoucherOrder> list);

    /**
     * 仅把未支付订单改为已取消；已支付/已核销/退款中不命中。
     */
    @Update("UPDATE tb_voucher_order SET status = 4, cancel_time = #{cancelTime} "
            + "WHERE id = #{orderId} AND status = 1")
    int cancelIfUnpaid(@Param("orderId") Long orderId,
                       @Param("cancelTime") LocalDateTime cancelTime);

    /**
     * 仅把本人的未支付订单改为已支付；支付与取消并发时由该 CAS 裁决。
     */
    @Update("UPDATE tb_voucher_order SET status = 2, pay_time = #{payTime}, verify_code = #{verifyCode} "
            + "WHERE id = #{orderId} AND user_id = #{userId} AND status = 1")
    int payIfPending(@Param("orderId") Long orderId,
                     @Param("userId") Long userId,
                     @Param("payTime") LocalDateTime payTime,
                     @Param("verifyCode") String verifyCode);

    /**
     * 申请退款：仅把本人的已支付/已核销订单改为退款中；与核销、取消并发时由该 CAS 裁决。
     */
    @Update("UPDATE tb_voucher_order SET status = 5 "
            + "WHERE id = #{orderId} AND user_id = #{userId} AND status IN (2, 3)")
    int markRefunding(@Param("orderId") Long orderId,
                      @Param("userId") Long userId);

    /**
     * 退款成功：仅把退款中的订单改为已退款。
     * 状态 6 后 active_key 生成列为 NULL，唯一索引自动释放，允许重新下单。
     */
    @Update("UPDATE tb_voucher_order SET status = 6, refund_time = #{refundTime} "
            + "WHERE id = #{orderId} AND status = 5")
    int markRefunded(@Param("orderId") Long orderId,
                     @Param("refundTime") LocalDateTime refundTime);

    /**
     * 扫描超时未支付订单，走 idx_status_create。
     */
    @Select("SELECT id FROM tb_voucher_order WHERE status = 1 AND create_time < #{before} "
            + "ORDER BY create_time LIMIT #{limit}")
    List<Long> selectTimeoutIds(@Param("before") LocalDateTime before,
                                @Param("limit") int limit);
}