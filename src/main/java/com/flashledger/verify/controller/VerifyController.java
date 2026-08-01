package com.flashledger.verify.controller;

import com.flashledger.common.Result;
import com.flashledger.verify.dto.VerifyRequest;
import com.flashledger.verify.dto.VerifyVO;
import com.flashledger.verify.service.VerifyService;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 券核销接口。
 */
@RestController
@RequestMapping("/api/v1/verify")
@PreAuthorize("hasAnyRole('ADMIN', 'MERCHANT')")
public class VerifyController {

    private final VerifyService verifyService;

    public VerifyController(VerifyService verifyService) {
        this.verifyService = verifyService;
    }

    @PostMapping
    public Result<VerifyVO> verify(@Valid @RequestBody VerifyRequest request) {
        return Result.ok(verifyService.verify(request));
    }

    /**
     * 撤销核销：订单从已核销退回已支付，并冲正当日草稿日结。
     */
    @PostMapping("/{orderId}/revoke")
    public Result<VerifyVO> revoke(@PathVariable Long orderId) {
        return Result.ok(verifyService.revoke(orderId));
    }
}
