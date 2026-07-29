package com.flashledger.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.flashledger.order.domain.VoucherOrder;
import com.flashledger.order.dto.AdminOrderRow;
import com.flashledger.order.dto.OrderFlowRow;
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
            + "(id, user_id, voucher_id, buyer_key, amount, status, create_time) VALUES "
            + "<foreach collection='list' item='item' separator=','>"
            + "(#{item.id}, #{item.userId}, #{item.voucherId}, #{item.buyerKey}, "
            + "#{item.amount}, #{item.status}, #{item.createTime})"
            + "</foreach>"
            + "</script>")
    int insertIgnoreBatch(@Param("list") List<VoucherOrder> list);

    /**
     * 按秒杀永久限购键查询已有订单，用于 Redis 占位丢失时的兜底补偿。
     */
    @Select("SELECT id, user_id, voucher_id, buyer_key, amount, status, create_time "
            + "FROM tb_voucher_order WHERE buyer_key = #{buyerKey}")
    VoucherOrder selectByBuyerKey(@Param("buyerKey") String buyerKey);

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
     * 秒杀订单的 buyer_key 永久保留，退款后仍不能再次购买同一张秒杀券。
     */
    @Update("UPDATE tb_voucher_order SET status = 6, refund_time = #{refundTime} "
            + "WHERE id = #{orderId} AND status = 5")
    int markRefunded(@Param("orderId") Long orderId,
                     @Param("refundTime") LocalDateTime refundTime);

    /**
     * 退款失败人工放弃：仅把退款中的订单恢复为已支付或已核销（保留 use_time/verify_code）。
     */
    @Update("UPDATE tb_voucher_order SET status = #{targetStatus} "
            + "WHERE id = #{orderId} AND status = 5")
    int restoreAfterRefundAbandon(@Param("orderId") Long orderId,
                                  @Param("targetStatus") int targetStatus);

    /**
     * 扫描已支付未核销且券已过期的订单，跳过已有退款单的订单。
     * 普通券与秒杀券统一以 tb_voucher.end_time 判定过期。
     */
    @Select("SELECT o.id FROM tb_voucher_order o "
            + "JOIN tb_voucher v ON v.id = o.voucher_id "
            + "LEFT JOIN tb_refund_order r ON r.order_id = o.id "
            + "WHERE o.status = 2 AND v.end_time <= #{now} AND r.id IS NULL "
            + "ORDER BY o.id LIMIT #{limit}")
    List<Long> selectExpiredPaidOrderIds(@Param("now") LocalDateTime now,
                                         @Param("limit") int limit);

    /**
     * 过期券自动退款：仅把已支付订单改为退款中，与核销、人工退款并发时由该 CAS 裁决。
     */
    @Update("UPDATE tb_voucher_order SET status = 5 "
            + "WHERE id = #{orderId} AND user_id = #{userId} AND status = 2")
    int markExpiredRefunding(@Param("orderId") Long orderId,
                             @Param("userId") Long userId);

    /**
     * 扫描超时未支付订单，走 idx_status_create。
     */
    @Select("SELECT id FROM tb_voucher_order WHERE status = 1 AND create_time < #{before} "
            + "ORDER BY create_time LIMIT #{limit}")
    List<Long> selectTimeoutIds(@Param("before") LocalDateTime before,
                                @Param("limit") int limit);

    /**
     * 商户流水分页：按券所属店铺过滤，date 口径为下单时间的自然日，按下单时间倒序。
     */
    @Select("<script>"
            + "SELECT o.id AS orderId, o.voucher_id AS voucherId, v.title AS voucherTitle, "
            + "o.amount AS amount, o.status AS status, o.create_time AS createTime, "
            + "o.pay_time AS payTime, o.use_time AS useTime, o.refund_time AS refundTime "
            + "FROM tb_voucher_order o JOIN tb_voucher v ON v.id = o.voucher_id "
            + "WHERE v.shop_id = #{shopId} "
            + "<if test='status != null'>AND o.status = #{status} </if>"
            + "<if test='start != null'>AND o.create_time &gt;= #{start} "
            + "AND o.create_time &lt; #{end} </if>"
            + "ORDER BY o.create_time DESC, o.id DESC"
            + "</script>")
    Page<OrderFlowRow> selectFlowPage(Page<OrderFlowRow> page,
                                      @Param("shopId") Long shopId,
                                      @Param("start") LocalDateTime start,
                                      @Param("end") LocalDateTime end,
                                      @Param("status") Integer status);

    /**
     * 管理端全平台订单分页：可选按店铺、状态、下单自然日过滤，按下单时间倒序。
     */
    @Select("<script>"
            + "SELECT v.shop_id AS shopId, s.name AS shopName, o.user_id AS userId, "
            + "o.id AS orderId, v.title AS voucherTitle, o.amount AS amount, o.status AS status, "
            + "o.create_time AS createTime, o.pay_time AS payTime, "
            + "o.use_time AS useTime, o.refund_time AS refundTime, "
            + "r.id AS refundId, r.status AS refundStatus, r.reason AS refundReason "
            + "FROM tb_voucher_order o "
            + "JOIN tb_voucher v ON v.id = o.voucher_id "
            + "JOIN tb_shop s ON s.id = v.shop_id "
            + "LEFT JOIN tb_refund_order r ON r.order_id = o.id "
            + "WHERE o.status &lt;&gt; 0 "
            + "<if test='shopId != null'>AND v.shop_id = #{shopId} </if>"
            + "<if test='status != null'>AND o.status = #{status} </if>"
            + "<if test='start != null'>AND o.create_time &gt;= #{start} "
            + "AND o.create_time &lt; #{end} </if>"
            + "ORDER BY o.create_time DESC, o.id DESC"
            + "</script>")
    Page<AdminOrderRow> selectAdminOrderPage(Page<AdminOrderRow> page,
                                             @Param("shopId") Long shopId,
                                             @Param("start") LocalDateTime start,
                                             @Param("end") LocalDateTime end,
                                             @Param("status") Integer status);
}