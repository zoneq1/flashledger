package com.flashledger.shop.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.flashledger.shop.domain.Shop;
import com.flashledger.shop.dto.ShopVO;
import com.flashledger.shop.mapper.ShopMapper;
import com.flashledger.voucher.domain.Voucher;
import com.flashledger.voucher.mapper.VoucherMapper;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 店铺只读服务。
 */
@Service
public class ShopService {

    private final ShopMapper shopMapper;
    private final VoucherMapper voucherMapper;

    public ShopService(ShopMapper shopMapper, VoucherMapper voucherMapper) {
        this.shopMapper = shopMapper;
        this.voucherMapper = voucherMapper;
    }

    public List<ShopVO> list() {
        List<Shop> shops = shopMapper.selectList(
                new LambdaQueryWrapper<Shop>().orderByAsc(Shop::getId));
        return shops.stream().map(this::toVO).toList();
    }

    private ShopVO toVO(Shop shop) {
        Long voucherCount = voucherMapper.selectCount(
                new LambdaQueryWrapper<Voucher>()
                        .eq(Voucher::getShopId, shop.getId())
                        .eq(Voucher::getStatus, 1));
        String shortName = shop.getName() == null || !shop.getName().contains("·")
                ? shop.getName()
                : shop.getName().substring(0, shop.getName().indexOf('·'));
        String cover = "cover-" + ((shop.getId() - 1) % 4 + 1);
        return new ShopVO(
                shop.getId(),
                shop.getName(),
                shortName,
                shop.getName() + "，欢迎到店体验。",
                shop.getArea(),
                "精选商户",
                cover,
                voucherCount,
                shop.getOpenHours());
    }
}