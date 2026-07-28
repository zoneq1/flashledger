package com.flashledger.settle.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.settle.domain.SettlementDaily;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 日结单 Mapper：口径只读订单明细，写侧用 uk_shop_date 幂等覆盖草稿。
 */
@Mapper
public interface SettlementDailyMapper extends BaseMapper<SettlementDaily> {

    /**
     * 当日已核销笔数：status=3 且 use_time 落在 [start, end)。
     */
    @Select("SELECT COUNT(*) FROM tb_voucher_order o "
            + "JOIN tb_voucher v ON v.id = o.voucher_id "
            + "WHERE v.shop_id = #{shopId} AND o.status = 3 "
            + "AND o.use_time >= #{start} AND o.use_time < #{end}")
    int countUsed(@Param("shopId") Long shopId,
                  @Param("start") LocalDateTime start,
                  @Param("end") LocalDateTime end);

    /**
     * 当日已核销金额：status=3 且 use_time 落在 [start, end)。
     */
    @Select("SELECT COALESCE(SUM(o.amount), 0) FROM tb_voucher_order o "
            + "JOIN tb_voucher v ON v.id = o.voucher_id "
            + "WHERE v.shop_id = #{shopId} AND o.status = 3 "
            + "AND o.use_time >= #{start} AND o.use_time < #{end}")
    BigDecimal sumUsedAmount(@Param("shopId") Long shopId,
                             @Param("start") LocalDateTime start,
                             @Param("end") LocalDateTime end);

    /**
     * 当日退款金额：原订单已核销过（use_time 非空）且 refund_time 落在 [start, end)。
     */
    @Select("SELECT COALESCE(SUM(o.amount), 0) FROM tb_voucher_order o "
            + "JOIN tb_voucher v ON v.id = o.voucher_id "
            + "WHERE v.shop_id = #{shopId} AND o.status = 6 AND o.use_time IS NOT NULL "
            + "AND o.refund_time >= #{start} AND o.refund_time < #{end}")
    BigDecimal sumRefundAmount(@Param("shopId") Long shopId,
                               @Param("start") LocalDateTime start,
                               @Param("end") LocalDateTime end);

    /**
     * 统计日有核销或退款活动的商户列表，供每日全量重算遍历。
     */
    @Select("SELECT DISTINCT v.shop_id FROM tb_voucher_order o "
            + "JOIN tb_voucher v ON v.id = o.voucher_id "
            + "WHERE v.shop_id IS NOT NULL AND ("
            + "(o.status = 3 AND o.use_time >= #{start} AND o.use_time < #{end}) "
            + "OR (o.status = 6 AND o.use_time IS NOT NULL "
            + "AND o.refund_time >= #{start} AND o.refund_time < #{end})) "
            + "ORDER BY v.shop_id")
    List<Long> selectActiveShopIds(@Param("start") LocalDateTime start,
                                   @Param("end") LocalDateTime end);

    /**
     * 按 (shop_id, stat_date) 幂等写入草稿；已确认行（status=1）不被覆盖。
     */
    @Insert("INSERT INTO tb_settlement_daily "
            + "(shop_id, stat_date, order_count, used_amount, refund_amount, net_amount, "
            + "commission_rate, platform_fee, merchant_amount, status, create_time) "
            + "VALUES (#{shopId}, #{statDate}, #{orderCount}, #{usedAmount}, #{refundAmount}, "
            + "#{netAmount}, #{commissionRate}, #{platformFee}, #{merchantAmount}, 0, NOW(3)) "
            + "ON DUPLICATE KEY UPDATE "
            + "order_count = IF(tb_settlement_daily.status = 0, VALUES(order_count), order_count), "
            + "used_amount = IF(tb_settlement_daily.status = 0, VALUES(used_amount), used_amount), "
            + "refund_amount = IF(tb_settlement_daily.status = 0, VALUES(refund_amount), refund_amount), "
            + "net_amount = IF(tb_settlement_daily.status = 0, VALUES(net_amount), net_amount), "
            + "commission_rate = IF(tb_settlement_daily.status = 0, VALUES(commission_rate), commission_rate), "
            + "platform_fee = IF(tb_settlement_daily.status = 0, VALUES(platform_fee), platform_fee), "
            + "merchant_amount = IF(tb_settlement_daily.status = 0, VALUES(merchant_amount), merchant_amount)")
    int upsertDraft(SettlementDaily daily);

    /**
     * 按商户与日期查日结单，不存在返回 null。
     */
    @Select("SELECT * FROM tb_settlement_daily WHERE shop_id = #{shopId} AND stat_date = #{statDate}")
    SettlementDaily selectByShopAndDate(@Param("shopId") Long shopId,
                                        @Param("statDate") LocalDate statDate);

    /**
     * 按商户与日期锁查日结单，供核销撤销判断是否已确认。
     */
    @Select("SELECT * FROM tb_settlement_daily WHERE shop_id = #{shopId} AND stat_date = #{statDate} FOR UPDATE")
    SettlementDaily selectByShopAndDateForUpdate(@Param("shopId") Long shopId,
                                                 @Param("statDate") LocalDate statDate);

    /**
     * 确认日结单 CAS：仅草稿且金额口径未变化时可改为已确认。
     * 与核销撤销并发时，防止按旧金额确认。
     */
    @Update("UPDATE tb_settlement_daily SET status = 1 "
            + "WHERE id = #{id} AND status = 0 "
            + "AND order_count = #{orderCount} "
            + "AND used_amount = #{usedAmount} "
            + "AND refund_amount = #{refundAmount} "
            + "AND net_amount = #{netAmount} "
            + "AND commission_rate = #{commissionRate} "
            + "AND platform_fee = #{platformFee} "
            + "AND merchant_amount = #{merchantAmount}")
    int confirmIfDraft(SettlementDaily expected);
}
