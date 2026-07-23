package com.flashledger.shop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.shop.domain.Shop;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

/**
 * 店铺 Mapper。
 */
@Mapper
public interface ShopMapper extends BaseMapper<Shop> {

    /**
     * 仅更新店铺佣金率，避免覆盖其他字段。
     */
    @Update("UPDATE tb_shop SET commission_rate = #{commissionRate} WHERE id = #{id}")
    int updateCommissionRate(@Param("id") Long id, @Param("commissionRate") BigDecimal commissionRate);
}