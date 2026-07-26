package com.flashledger.wallet.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.wallet.domain.MerchantWallet;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

/**
 * 商户钱包 Mapper：余额变更全部用条件更新 + 行锁，避免并发提现超扣。
 */
@Mapper
public interface MerchantWalletMapper extends BaseMapper<MerchantWallet> {

    /**
     * 钱包不存在时补建零余额账户，已有账户不重置。
     */
    @Insert("INSERT IGNORE INTO tb_merchant_wallet (shop_id) VALUES (#{shopId})")
    int insertIfAbsent(@Param("shopId") Long shopId);

    /**
     * 锁定钱包行，串行化同一店铺的入账、冻结与打款。
     */
    @Select("SELECT * FROM tb_merchant_wallet WHERE shop_id = #{shopId} FOR UPDATE")
    MerchantWallet selectForUpdate(@Param("shopId") Long shopId);

    /**
     * 日结入账：可用余额增加，允许为负。
     */
    @Update("UPDATE tb_merchant_wallet "
            + "SET available_balance = available_balance + #{amount} "
            + "WHERE shop_id = #{shopId}")
    int addAvailable(@Param("shopId") Long shopId, @Param("amount") BigDecimal amount);

    /**
     * 申请提现：可用余额转为冻结余额，余额不足时更新 0 行。
     */
    @Update("UPDATE tb_merchant_wallet "
            + "SET available_balance = available_balance - #{amount}, "
            + "frozen_balance = frozen_balance + #{amount} "
            + "WHERE shop_id = #{shopId} AND available_balance >= #{amount}")
    int freeze(@Param("shopId") Long shopId, @Param("amount") BigDecimal amount);

    /**
     * 审核通过：冻结余额转为累计已打款。
     */
    @Update("UPDATE tb_merchant_wallet "
            + "SET frozen_balance = frozen_balance - #{amount}, "
            + "total_withdrawn = total_withdrawn + #{amount} "
            + "WHERE shop_id = #{shopId} AND frozen_balance >= #{amount}")
    int approveWithdrawal(@Param("shopId") Long shopId, @Param("amount") BigDecimal amount);

    /**
     * 审核驳回：冻结余额退回可用余额。
     */
    @Update("UPDATE tb_merchant_wallet "
            + "SET frozen_balance = frozen_balance - #{amount}, "
            + "available_balance = available_balance + #{amount} "
            + "WHERE shop_id = #{shopId} AND frozen_balance >= #{amount}")
    int rejectWithdrawal(@Param("shopId") Long shopId, @Param("amount") BigDecimal amount);
}
