package com.flashledger.voucher.controller;

import com.flashledger.common.Result;
import com.flashledger.user.service.MerchantGuard;
import com.flashledger.voucher.dto.AdminVoucherVO;
import com.flashledger.voucher.dto.CreateVoucherRequest;
import com.flashledger.voucher.dto.PublishVoucherRequest;
import com.flashledger.voucher.dto.UpdateVoucherRequest;
import com.flashledger.voucher.service.AdminVoucherService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 商户端券接口：仅能操作绑定店铺的券，店铺 id 取自当前登录商户。
 */
@RestController
@RequestMapping("/api/v1/merchant/voucher")
public class MerchantVoucherController {

    private final MerchantGuard merchantGuard;
    private final AdminVoucherService adminVoucherService;

    public MerchantVoucherController(MerchantGuard merchantGuard,
                                     AdminVoucherService adminVoucherService) {
        this.merchantGuard = merchantGuard;
        this.adminVoucherService = adminVoucherService;
    }

    @PostMapping
    public Result<AdminVoucherVO> create(@Valid @RequestBody CreateVoucherRequest request) {
        Long shopId = merchantGuard.requireShopId();
        return Result.ok(adminVoucherService.createForShop(request, shopId));
    }

    @GetMapping("/list")
    public Result<List<AdminVoucherVO>> list() {
        Long shopId = merchantGuard.requireShopId();
        return Result.ok(adminVoucherService.list(shopId));
    }

    @PostMapping("/{id}/publish")
    public Result<AdminVoucherVO> publish(@PathVariable Long id,
                                          @Valid @RequestBody PublishVoucherRequest request) {
        Long shopId = merchantGuard.requireShopId();
        return Result.ok(adminVoucherService.publishForShop(id, request, shopId));
    }

    @PutMapping("/{id}")
    public Result<AdminVoucherVO> update(@PathVariable Long id,
                                         @Valid @RequestBody UpdateVoucherRequest request) {
        Long shopId = merchantGuard.requireShopId();
        return Result.ok(adminVoucherService.updateForShop(id, request, shopId));
    }
}
