package com.flashledger.user.controller;

import com.flashledger.common.Result;
import com.flashledger.user.dto.CreateMerchantRequest;
import com.flashledger.user.dto.MerchantVO;
import com.flashledger.user.dto.UpdateMerchantShopRequest;
import com.flashledger.user.dto.UpdateMerchantStatusRequest;
import com.flashledger.user.service.AdminMerchantService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理端商户管理接口；路径由 AdminInterceptor 做管理员校验。
 */
@RestController
@RequestMapping("/api/v1/admin/merchant")
public class AdminMerchantController {

    private final AdminMerchantService adminMerchantService;

    public AdminMerchantController(AdminMerchantService adminMerchantService) {
        this.adminMerchantService = adminMerchantService;
    }

    @GetMapping("/list")
    public Result<List<MerchantVO>> list() {
        return Result.ok(adminMerchantService.list());
    }

    @PostMapping
    public Result<MerchantVO> create(@Valid @RequestBody CreateMerchantRequest request) {
        return Result.ok(adminMerchantService.create(request));
    }

    @PostMapping("/{id}/shop")
    public Result<MerchantVO> updateShop(@PathVariable Long id,
                                         @Valid @RequestBody UpdateMerchantShopRequest request) {
        return Result.ok(adminMerchantService.updateShop(id, request.shopId()));
    }

    @PostMapping("/{id}/status")
    public Result<MerchantVO> updateStatus(@PathVariable Long id,
                                           @Valid @RequestBody UpdateMerchantStatusRequest request) {
        return Result.ok(adminMerchantService.updateStatus(id, request.status()));
    }
}
