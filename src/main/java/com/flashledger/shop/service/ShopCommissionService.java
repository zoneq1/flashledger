package com.flashledger.shop.service;

import com.flashledger.common.BizException;
import com.flashledger.common.ResultCode;
import com.flashledger.shop.domain.Shop;
import com.flashledger.shop.dto.CommissionRateVO;
import com.flashledger.shop.mapper.ShopMapper;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

/**
 * 店铺佣金率服务：仅更新店铺佣金率，不影响已确认日结单的费率快照。
 */
@Service
public class ShopCommissionService {

    private final ShopMapper shopMapper;

    public ShopCommissionService(ShopMapper shopMapper) {
        this.shopMapper = shopMapper;
    }

    /**
     * 设置店铺佣金率：店铺必须存在，费率范围 0~1 且最多 4 位小数。
     */
    public CommissionRateVO updateCommissionRate(Long shopId, BigDecimal commissionRate) {
        Shop shop = shopMapper.selectById(shopId);
        if (shop == null) {
            throw new BizException(ResultCode.NOT_FOUND, "店铺不存在");
        }
        if (commissionRate == null
                || commissionRate.compareTo(BigDecimal.ZERO) < 0
                || commissionRate.compareTo(BigDecimal.ONE) > 0
                || commissionRate.scale() > 4) {
            throw new BizException(ResultCode.PARAM_INVALID, "佣金率必须在 0 到 1 之间且最多 4 位小数");
        }
        shopMapper.updateCommissionRate(shopId, commissionRate);
        return new CommissionRateVO(shopId, commissionRate);
    }
}
