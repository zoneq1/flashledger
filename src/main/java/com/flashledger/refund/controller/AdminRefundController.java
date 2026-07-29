package com.flashledger.refund.controller;

import com.flashledger.common.Result;
import com.flashledger.refund.dto.RefundAbandonRequest;
import com.flashledger.refund.dto.RefundAbandonVO;
import com.flashledger.refund.service.RefundAbandonService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端退款人工处理：放弃退款失败订单，路径由 AdminInterceptor 限定仅管理员访问。
 */
@RestController
@RequestMapping("/api/v1/admin/refund")
public class AdminRefundController {

    private final RefundAbandonService refundAbandonService;

    public AdminRefundController(RefundAbandonService refundAbandonService) {
        this.refundAbandonService = refundAbandonService;
    }

    @PostMapping("/{orderId}/abandon")
    public Result<RefundAbandonVO> abandon(@PathVariable Long orderId,
                                           @Valid @RequestBody RefundAbandonRequest request) {
        return Result.ok(refundAbandonService.abandon(orderId, request.reason()));
    }
}
