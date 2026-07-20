package com.flashledger.voucher.controller;

import com.flashledger.common.Result;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理端券创建、列表与发布/下架接口；路径由 AdminInterceptor 做管理员校验。
 */
@RestController
@RequestMapping("/api/v1/admin/voucher")
public class AdminVoucherController {

    private final AdminVoucherService adminVoucherService;

    public AdminVoucherController(AdminVoucherService adminVoucherService) {
        this.adminVoucherService = adminVoucherService;
    }

    @PostMapping
    public Result<AdminVoucherVO> create(@Valid @RequestBody CreateVoucherRequest request) {
        return Result.ok(adminVoucherService.create(request));
    }

    @GetMapping("/list")
    public Result<List<AdminVoucherVO>> list(@RequestParam(required = false) Long shopId) {
        return Result.ok(adminVoucherService.list(shopId));
    }

    @PostMapping("/{id}/publish")
    public Result<AdminVoucherVO> publish(@PathVariable Long id,
                                          @Valid @RequestBody PublishVoucherRequest request) {
        return Result.ok(adminVoucherService.publish(id, request));
    }

    @PutMapping("/{id}")
    public Result<AdminVoucherVO> update(@PathVariable Long id,
                                         @Valid @RequestBody UpdateVoucherRequest request) {
        return Result.ok(adminVoucherService.update(id, request));
    }
}
