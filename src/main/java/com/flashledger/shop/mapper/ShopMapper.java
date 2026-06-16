package com.flashledger.shop.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.flashledger.shop.domain.Shop;
import org.apache.ibatis.annotations.Mapper;

/**
 * 店铺 Mapper。
 */
@Mapper
public interface ShopMapper extends BaseMapper<Shop> {
}