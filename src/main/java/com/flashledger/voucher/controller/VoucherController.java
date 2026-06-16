package com.flashledger.voucher.controller;

import com.flashledger.common.Result;
import com.flashledger.voucher.dto.VoucherDetailVO;
import com.flashledger.voucher.dto.VoucherVO;
import com.flashledger.voucher.service.VoucherService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 券只读接口。
 */
@RestController
@RequestMapping("/api/v1/voucher")
public class VoucherController {

    private final VoucherService voucherService;

    public VoucherController(VoucherService voucherService) {
        this.voucherService = voucherService;
    }

    @GetMapping("/list")
    public Result<List<VoucherVO>> list(@RequestParam Long shopId) {
        return Result.ok(voucherService.listByShop(shopId));
    }

    @GetMapping("/{id}")
    public Result<VoucherDetailVO> detail(@PathVariable Long id) {
        return Result.ok(voucherService.detail(id));
    }
}