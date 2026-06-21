package com.flashledger.voucher.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.voucher.domain.Voucher;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/**
 * 代金券 Mapper。
 */
@Mapper
public interface VoucherMapper extends BaseMapper<Voucher> {

    /**
     * 冻结活动：对账发现 diff &lt; 0 时置 status=0，只人工解冻。
     */
    @Update("UPDATE tb_voucher SET status = #{status} WHERE id = #{id}")
    int updateStatus(@Param("id") Long id, @Param("status") int status);
}