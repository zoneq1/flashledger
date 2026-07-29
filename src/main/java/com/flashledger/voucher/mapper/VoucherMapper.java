package com.flashledger.voucher.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.voucher.domain.Voucher;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 代金券 Mapper。
 */
@Mapper
public interface VoucherMapper extends BaseMapper<Voucher> {

    /**
     * 按券 id 查询所属店铺 id，用于日结草稿重算等场景。
     */
    @Select("SELECT shop_id FROM tb_voucher WHERE id = #{voucherId}")
    Long selectShopIdByVoucherId(@Param("voucherId") Long voucherId);

    /**
     * 冻结活动：对账发现 diff &lt; 0 时置 status=0，只人工解冻。
     */
    @Update("UPDATE tb_voucher SET status = #{status} WHERE id = #{id}")
    int updateStatus(@Param("id") Long id, @Param("status") int status);

    /**
     * 按期望状态条件更新，发布/下架并发时由该 CAS 裁决。
     */
    @Update("UPDATE tb_voucher SET status = #{to} WHERE id = #{id} AND status = #{from}")
    int updateStatusIf(@Param("id") Long id,
                       @Param("from") int from,
                       @Param("to") int to);

    /**
     * 过期自动下架：只把已超过结束时间且仍在上架的秒杀券置为过期状态。
     */
    @Update("UPDATE tb_voucher SET status = 3 "
            + "WHERE type = 1 AND status = 1 AND end_time <= #{now}")
    int expireSeckill(@Param("now") LocalDateTime now);

    /**
     * 普通券扣库存：条件更新保证不超卖，校验类型、状态与活动时间。
     */
    @Update("UPDATE tb_voucher SET stock = stock - 1, sold = sold + 1 "
            + "WHERE id = #{id} AND type = 0 AND status = 1 AND stock > 0 "
            + "AND begin_time <= #{now} AND end_time > #{now}")
    int decreaseStock(@Param("id") Long id,
                      @Param("now") LocalDateTime now);

    /**
     * 普通券取消回补库存。
     */
    @Update("UPDATE tb_voucher SET stock = stock + 1, sold = sold - 1 "
            + "WHERE id = #{id} AND type = 0 AND sold > 0")
    int restoreStock(@Param("id") Long id);
}