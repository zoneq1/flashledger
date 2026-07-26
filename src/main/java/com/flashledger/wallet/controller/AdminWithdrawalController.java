package com.flashledger.wallet.controller;

import com.flashledger.common.Result;
import com.flashledger.wallet.dto.RejectWithdrawalRequest;
import com.flashledger.wallet.dto.WithdrawalPageVO;
import com.flashledger.wallet.dto.WithdrawalVO;
import com.flashledger.wallet.service.AdminWithdrawalService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端提现审核接口；路径由 AdminInterceptor 做管理员校验。
 */
@RestController
@RequestMapping("/api/v1/admin/withdrawal")
public class AdminWithdrawalController {

    private final AdminWithdrawalService adminWithdrawalService;

    public AdminWithdrawalController(AdminWithdrawalService adminWithdrawalService) {
        this.adminWithdrawalService = adminWithdrawalService;
    }

    @GetMapping("/page")
    public Result<WithdrawalPageVO> page(@RequestParam(required = false) Long shopId,
                                         @RequestParam(required = false) Integer status,
                                         @RequestParam(defaultValue = "1") int page,
                                         @RequestParam(defaultValue = "20") int size) {
        return Result.ok(adminWithdrawalService.page(shopId, status, page, size));
    }

    @PostMapping("/{id}/approve")
    public Result<WithdrawalVO> approve(@PathVariable Long id) {
        return Result.ok(adminWithdrawalService.approve(id));
    }

    @PostMapping("/{id}/reject")
    public Result<WithdrawalVO> reject(@PathVariable Long id,
                                       @Valid @RequestBody RejectWithdrawalRequest request) {
        return Result.ok(adminWithdrawalService.reject(id, request.reason()));
    }
}
