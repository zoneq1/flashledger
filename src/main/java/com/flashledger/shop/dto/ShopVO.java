package com.flashledger.shop.dto;

/**
 * 店铺列表视图。
 */
public record ShopVO(
        Long id,
        String name,
        String shortName,
        String description,
        String area,
        String tag,
        String cover,
        Long voucherCount,
        String openTime
) {
}