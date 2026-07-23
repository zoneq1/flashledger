package com.flashledger.shop.controller;

import com.flashledger.common.Result;
import com.flashledger.shop.dto.CommissionRateRequest;
import com.flashledger.shop.dto.CommissionRateVO;
import com.flashledger.shop.service.ShopCommissionService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端店铺接口（仅管理员，由 AdminInterceptor 鉴权）。
 */
@RestController
@RequestMapping("/api/v1/admin/shop")
public class AdminShopController {

    private final ShopCommissionService shopCommissionService;

    public AdminShopController(ShopCommissionService shopCommissionService) {
        this.shopCommissionService = shopCommissionService;
    }

    /**
     * 设置店铺佣金率。
     */
    @PutMapping("/{id}/commission-rate")
    public Result<CommissionRateVO> updateCommissionRate(
            @PathVariable Long id,
            @Valid @RequestBody CommissionRateRequest request) {
        return Result.ok(shopCommissionService.updateCommissionRate(id, request.commissionRate()));
    }
}
